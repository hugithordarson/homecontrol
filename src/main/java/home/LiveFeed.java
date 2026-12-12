package home;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;

import home.dirigera.Device;

/**
 * Live light state for open pages, as server-sent events at GET /api/events.
 *
 * Each open page holds one stream. While anyone's listening, a single poller reads
 * the lights every second and pushes a "lights" event whenever what the pages show
 * has changed: per light, everything LightDisplay renders; per room, whether it's lit
 * and its floor plan fill. A new listener gets the current state right away, and an
 * idle stream carries a comment every 15 seconds, so proxies keep it open and a
 * listener that's gone is noticed (the write fails, the adaptor closes the stream).
 */

public class LiveFeed {

	private static final Logger logger = LoggerFactory.getLogger( LiveFeed.class );

	private static final long POLL_INTERVAL_MS = 1000;
	private static final long HEARTBEAT_MS = 15000;

	/**
	 * A listener this far behind is dropped (it reconnects and starts over from the current state)
	 */
	private static final int MAX_QUEUED = 50;

	private static final Gson gson = new Gson();

	private static final Set<Listener> listeners = ConcurrentHashMap.newKeySet();

	private static Thread _poller;

	public record LightView( String cls, String bulb, String meta, int level, int kelvin, String hex ) {}

	public record RoomView( boolean on, String fill ) {}

	public record Update( Map<String, LightView> lights, Map<String, RoomView> rooms ) {}

	/**
	 * @return A new listener's stream: a reconnect delay, the current state, then every change until it's closed
	 */
	public static InputStream listen() {
		final Listener listener = new Listener();
		listener.send( "retry: 3000\n\n" );

		final String event = currentEvent();

		if( event != null ) {
			listener.send( event );
		}

		listeners.add( listener );
		startPollerIfNeeded();
		return listener;
	}

	public static int listenerCount() {
		return listeners.size();
	}

	private static synchronized void startPollerIfNeeded() {
		if( _poller == null ) {
			logger.info( "Live feed: started polling the lights" );
			_poller = Thread.ofVirtual().name( "LiveFeed poller" ).start( LiveFeed::poll );
		}
	}

	/**
	 * @return true if the poller should stop (nobody's listening); clears it under the same lock startPollerIfNeeded() takes, so a listener can't slip in unserved
	 */
	private static synchronized boolean stopPollerIfIdle() {
		if( listeners.isEmpty() ) {
			logger.info( "Live feed: nobody's listening, stopped polling" );
			_poller = null;
			return true;
		}

		return false;
	}

	private static void poll() {
		String last = null;

		while( !stopPollerIfIdle() ) {
			try {
				Thread.sleep( POLL_INTERVAL_MS );
			}
			catch( final InterruptedException e ) {
				return;
			}

			final String event = currentEvent();

			if( event != null && !event.equals( last ) ) {
				last = event;
				listeners.forEach( listener -> listener.send( event ) );
			}
		}
	}

	/**
	 * @return The lights as a "lights" event, or null if the hubs can't be read right now (listeners keep what they have)
	 */
	private static String currentEvent() {
		try {
			return "event: lights\ndata: " + gson.toJson( update( Hub.roomGroups( Hub.lightsSnapshot( POLL_INTERVAL_MS ) ) ) ) + "\n\n";
		}
		catch( final Exception e ) {
			logger.debug( "Couldn't read the lights for the live feed", e );
			return null;
		}
	}

	private static Update update( final List<Hub.RoomGroup> rooms ) {
		final Map<String, LightView> lights = new LinkedHashMap<>();
		final Map<String, RoomView> roomViews = new LinkedHashMap<>();

		for( final Hub.RoomGroup room : rooms ) {
			roomViews.put( room.id(), new RoomView( room.anyOn(), LightDisplay.roomFill( room ) ) );

			for( final Device light : room.lights() ) {
				lights.put( light.id(), new LightView(
						LightDisplay.cssClass( light ),
						LightDisplay.bulbStyle( light ),
						LightDisplay.meta( light ),
						LightDisplay.level( light ),
						LightDisplay.kelvin( light ),
						LightDisplay.colorHex( light ) ) );
			}
		}

		return new Update( lights, roomViews );
	}

	/**
	 * One open page's stream. Reading blocks until the next event, or answers a heartbeat
	 * comment after a quiet spell; closing (the adaptor does that when the page goes away) unsubscribes.
	 */
	private static class Listener extends InputStream {

		private static final byte[] END = new byte[0];
		private static final byte[] HEARTBEAT = ": ping\n\n".getBytes( StandardCharsets.UTF_8 );

		private final BlockingQueue<byte[]> _pieces = new LinkedBlockingQueue<>();
		private byte[] _piece = new byte[0];
		private int _position;

		void send( final String piece ) {
			if( _pieces.size() > MAX_QUEUED ) {
				logger.info( "Dropping a live feed listener that's fallen behind" );
				close();
				return;
			}

			_pieces.add( piece.getBytes( StandardCharsets.UTF_8 ) );
		}

		@Override
		public int read() throws IOException {
			final byte[] b = new byte[1];
			return read( b, 0, 1 ) == -1 ? -1 : b[0] & 0xff;
		}

		@Override
		public int read( final byte[] buffer, final int offset, final int length ) throws IOException {
			Objects.checkFromIndexSize( offset, length, buffer.length );

			if( length == 0 ) {
				return 0;
			}

			if( _piece != END && _position == _piece.length ) {
				try {
					final byte[] next = _pieces.poll( HEARTBEAT_MS, TimeUnit.MILLISECONDS );
					_piece = next != null ? next : HEARTBEAT;
					_position = 0;
				}
				catch( final InterruptedException e ) {
					close();
					throw new InterruptedIOException();
				}
			}

			if( _piece == END ) {
				return -1;
			}

			final int count = Math.min( length, _piece.length - _position );
			System.arraycopy( _piece, _position, buffer, offset, count );
			_position += count;
			return count;
		}

		@Override
		public void close() {
			if( listeners.remove( this ) ) {
				// Whatever's still queued is moot; end the stream at the next read
				_pieces.clear();
				_pieces.add( END );
			}
		}
	}
}
