package home;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

import home.dirigera.Device;

/**
 * Storage and application of scenes (persisted in ~/.homecontrol/scenes.json).
 */

public class Scenes {

	private static final org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger( Scenes.class );

	private static final Gson gson = new GsonBuilder().setPrettyPrinting().create();

	private static List<Scene> _scenes;

	public static synchronized List<Scene> all() {
		if( _scenes == null ) {
			if( Files.exists( scenesFile() ) ) {
				try {
					_scenes = gson.fromJson( Files.readString( scenesFile() ), new TypeToken<List<Scene>>() {}.getType() );
				}
				catch( final IOException e ) {
					throw new UncheckedIOException( "Could not read " + scenesFile(), e );
				}
			}

			// Copy-on-write: pages and fades iterate the list while edits land
			_scenes = _scenes == null ? new java.util.concurrent.CopyOnWriteArrayList<>() : new java.util.concurrent.CopyOnWriteArrayList<>( _scenes );
		}

		return _scenes;
	}

	public static Scene bySlug( final String slug ) {
		return all()
				.stream()
				.filter( scene -> scene.slug().equals( slug ) )
				.findFirst()
				.orElse( null );
	}

	/**
	 * Re-captures a scene from the current state of the lights, the way to "edit" a scene:
	 * arrange the lights, then update. Lights the app can't see right now (their hub is out
	 * of reach, as the other location's hub usually is) keep their entries; a scene is only
	 * rewritten from lights that were actually read.
	 */
	public static synchronized Scene updateFromCurrent( final String slug ) {
		final Scene scene = bySlug( slug );

		if( scene == null ) {
			throw new IllegalArgumentException( "No scene with slug " + slug );
		}

		return recapture( scene, scene.name() );
	}

	/**
	 * Rewrites a scene from the lights as they are now, under the given name (the slug stays).
	 * An entry for a light nobody reported is kept while its hub couldn't be asked, and
	 * dropped once its hub answered without it (the light was removed).
	 */
	private static Scene recapture( final Scene scene, final String name ) {
		final Hub.Fetch fetch = Hub.fetch();
		final List<Device> lights = fetch.lights();

		if( lights.isEmpty() ) {
			throw new IllegalStateException( "Couldn't read any lights right now (%s), so \"%s\" was left as it was".formatted( String.join( "; ", fetch.errors() ), scene.name() ) );
		}

		final Map<String, Scene.LightState> states = new LinkedHashMap<>( scene.states() != null ? scene.states() : Map.of() );
		final List<String> hubs = new ArrayList<>( scene.hubs() != null ? scene.hubs() : List.of() );

		states.keySet().removeIf( id -> {
			if( fetch.deviceIds().contains( id ) ) {
				return false;
			}

			// Which hub the light was on is known if we've seen it since the app started; if
			// not, it's gone for sure only when every hub answered
			final String owner = Hub.hubAddressForDevice( id );
			return owner != null ? fetch.answeredHubs().contains( owner ) : fetch.errors().isEmpty();
		} );

		for( final Device light : lights ) {
			final String hubAddress = Hub.hubAddressForDevice( light.id() );

			if( hubAddress != null && !hubs.contains( hubAddress ) ) {
				hubs.add( hubAddress );
			}

			states.put( light.id(), currentState( light ) );
		}

		final Scene updated = new Scene( name, scene.slug(), hubs, states );
		final List<Scene> scenes = all();
		scenes.set( scenes.indexOf( scene ), updated );
		save();
		return updated;
	}

	/**
	 * Snapshots the current state of every light into a new scene. Capturing under the name
	 * of an existing scene updates that one, as its Update button would (keeping lights
	 * that can't be seen right now).
	 */
	public static synchronized Scene captureCurrent( final String name ) {
		final Scene existing = bySlug( slugify( name ) );

		if( existing != null ) {
			return recapture( existing, name );
		}

		final Map<String, Scene.LightState> states = new LinkedHashMap<>();
		final List<String> hubs = new ArrayList<>();
		final List<Device> lights = Hub.lights();

		if( lights.isEmpty() ) {
			throw new IllegalStateException( "Couldn't read any lights right now (%s), so no scene was saved".formatted( String.join( "; ", Hub.fetchErrors() ) ) );
		}

		for( final Device light : lights ) {
			final String hubAddress = Hub.hubAddressForDevice( light.id() );

			if( hubAddress != null && !hubs.contains( hubAddress ) ) {
				hubs.add( hubAddress );
			}
			states.put( light.id(), currentState( light ) );
		}

		final Scene scene = new Scene( name, slugify( name ), hubs, states );

		final List<Scene> scenes = all();
		scenes.removeIf( other -> other.slug().equals( scene.slug() ) );
		scenes.add( scene );
		save();

		return scene;
	}

	/**
	 * @return A light's state as it is right now, in scene form. A color bulb showing a
	 * color gets its hue/saturation captured; a bulb in white mode (or without color
	 * support) gets its color temperature instead.
	 */
	public static Scene.LightState currentState( final Device light ) {
		final boolean inColorMode = light.inColorMode();

		return new Scene.LightState(
				light.on(),
				light.dimmable() ? light.attributes().lightLevel() : null,
				light.supportsColorTemperature() && !inColorMode ? light.attributes().colorTemperature() : null,
				inColorMode ? light.attributes().colorHue() : null,
				inColorMode ? light.attributes().colorSaturation() : null );
	}

	/**
	 * Sets one light's state in a scene, leaving every other light's entry untouched
	 * (including lights on hubs that are out of reach right now). The state is fitted
	 * to what the bulb can do, the way captureCurrent would have recorded it: a level
	 * only for dimmable bulbs, and either a color temperature or a hue/saturation,
	 * never both. A null state removes the light from the scene.
	 *
	 * @return The state as stored (null when removed)
	 */
	public static synchronized Scene.LightState setLightState( final String slug, final Device light, final Scene.LightState requested ) {
		final Scene scene = bySlug( slug );

		if( scene == null ) {
			throw new IllegalArgumentException( "No scene with slug " + slug );
		}

		final Map<String, Scene.LightState> states = new LinkedHashMap<>( scene.states() != null ? scene.states() : Map.of() );
		final List<String> hubs = scene.hubs() != null ? new ArrayList<>( scene.hubs() ) : null;
		final Scene.LightState stored = requested == null ? null : fit( light, requested );

		if( stored == null ) {
			states.remove( light.id() );
		}
		else {
			states.put( light.id(), stored );

			// Keep the scene's location record complete when a light from another hub joins
			final String hubAddress = Hub.hubAddressForDevice( light.id() );

			if( hubs != null && hubAddress != null && !hubs.contains( hubAddress ) ) {
				hubs.add( hubAddress );
			}
		}

		final List<Scene> scenes = all();
		scenes.set( scenes.indexOf( scene ), new Scene( scene.name(), scene.slug(), hubs, states ) );
		save();

		return stored;
	}

	private static Scene.LightState fit( final Device light, final Scene.LightState s ) {
		final boolean on = !Boolean.FALSE.equals( s.isOn() );
		final Integer level = light.dimmable() ? Math.clamp( s.lightLevel() != null ? s.lightLevel() : 100, 1, 100 ) : null;

		Integer kelvin = null;
		Double hue = null;
		Double saturation = null;

		if( s.colorHue() != null && s.colorSaturation() != null && light.supportsColor() ) {
			hue = Math.clamp( s.colorHue(), 0d, 360d );
			saturation = Math.clamp( s.colorSaturation(), 0d, 1d );
		}
		else if( s.colorTemperature() != null ) {
			if( light.supportsColorTemperature() ) {
				kelvin = Math.clamp( s.colorTemperature(), light.warmestTemperature(), light.coldestTemperature() );
			}
			else if( light.supportsColor() ) {
				// No temperature dialect on this bulb, say the same white in hue/saturation
				final double[] hs = home.dirigera.ColorMath.kelvinToHueSat( s.colorTemperature() );
				hue = hs[0];
				saturation = hs[1];
			}
		}

		return new Scene.LightState( on, level, kelvin, hue, saturation );
	}

	/**
	 * Sends one light its state from a scene right away, for previewing an edit on the real bulb
	 */
	public static void applyLight( final String slug, final String deviceId ) {
		final Scene scene = bySlug( slug );
		final Scene.LightState state = scene != null && scene.states() != null ? scene.states().get( deviceId ) : null;

		if( state == null ) {
			return;
		}

		final Device device = Hub.lightsSnapshot( 3000 ).stream().filter( d -> d.id().equals( deviceId ) ).findFirst().orElse( null );
		cancelFade( deviceId );
		Effects.stopCyclingLight( deviceId );
		applyToLight( deviceId, device, state, 0, new java.util.concurrent.atomic.AtomicInteger(), new java.util.concurrent.atomic.AtomicInteger() );
	}

	/**
	 * Renames a scene; the slug follows the name. Refuses a name whose slug would
	 * collide with another scene.
	 */
	public static synchronized void rename( final String slug, final String newName ) {
		final Scene scene = bySlug( slug );

		if( scene == null ) {
			throw new IllegalArgumentException( "No scene with slug " + slug );
		}

		final String newSlug = slugify( newName );
		final Scene collision = bySlug( newSlug );

		if( collision != null && collision != scene ) {
			throw new IllegalArgumentException( "There's already a scene called \"%s\"".formatted( collision.name() ) );
		}

		final List<Scene> scenes = all();
		scenes.set( scenes.indexOf( scene ), new Scene( newName.trim(), newSlug, scene.hubs(), scene.states() ) );
		save();

		// Schedules refer to scenes by slug
		if( !newSlug.equals( slug ) ) {
			Schedules.sceneRenamed( slug, newSlug );
		}
	}

	/**
	 * Deletes a scene. Refuses while a schedule uses it, since that schedule would then do nothing.
	 */
	public static synchronized void delete( final String slug ) {
		final List<Schedules.Schedule> using = Schedules.usingScene( slug );

		if( !using.isEmpty() ) {
			throw new IllegalArgumentException( "Scheduled in %s; delete or change %s first".formatted(
					String.join( ", ", using.stream().map( s -> "\"" + s.name() + "\"" ).toList() ),
					using.size() == 1 ? "that schedule" : "those schedules" ) );
		}

		all().removeIf( scene -> scene.slug().equals( slug ) );
		save();
	}

	/**
	 * Applies a scene: each light is sent its stored state. isOn and lightLevel are
	 * sent as separate patches — the hub is picky about combined attribute updates.
	 * Lights are handled concurrently (one virtual thread each, throttled per hub by
	 * DirigeraClient) so the apartment changes semi-simultaneously rather than
	 * cascading light by light. Lights whose hub is unreachable (e.g. the scene is
	 * for the other location) are skipped rather than aborting the rest of the scene.
	 *
	 * @return null when everything applied, otherwise a human-readable note about the skipped lights
	 */
	public static String apply( final String slug ) {
		return transitionTo( slug, java.time.Duration.ZERO, null );
	}

	/**
	 * The hub's per-patch transitionTime tops out around 100 minutes (Zigbee counts
	 * tenths of a second in 16 bits); longer requests are clamped.
	 */
	private static final long MAX_TRANSITION_MS = 6_000_000;

	/**
	 * Fades the lights into a scene over a duration — the bulbs do the fading via
	 * transitionTime, so it costs one command per attribute regardless of length.
	 * A zero duration applies the scene at once.
	 *
	 * @param roomIds limit the transition to lights in these hub rooms (null = all)
	 * @return null when everything applied, otherwise a human-readable note
	 */
	public static String transitionTo( final String slug, final java.time.Duration duration, final List<String> roomIds ) {
		final Scene scene = bySlug( slug );

		if( scene == null ) {
			throw new IllegalArgumentException( "No scene with slug " + slug );
		}

		final int transitionMs = (int)Math.min( MAX_TRANSITION_MS, Math.max( 0, duration.toMillis() ) );
		final Map<String, Device> devices = new java.util.HashMap<>();

		for( final Device light : Hub.lightsSnapshot( 3000 ) ) {
			devices.put( light.id(), light );
		}

		final java.util.concurrent.atomic.AtomicInteger unreachable = new java.util.concurrent.atomic.AtomicInteger();
		final java.util.concurrent.atomic.AtomicInteger failed = new java.util.concurrent.atomic.AtomicInteger();
		int included = 0;

		try( final var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor() ) {
			for( final Map.Entry<String, Scene.LightState> entry : scene.states().entrySet() ) {
				final Device device = devices.get( entry.getKey() );

				if( roomIds != null && ( device == null || !roomIds.contains( device.roomId() ) ) ) {
					continue;
				}

				included++;
				cancelFade( entry.getKey() );
				Effects.stopCyclingLight( entry.getKey() );
				executor.submit( () -> applyToLight( entry.getKey(), device, entry.getValue(), transitionMs, unreachable, failed ) );
			}
		}

		if( unreachable.get() == 0 && failed.get() == 0 ) {
			return null;
		}

		final StringBuilder note = new StringBuilder();

		if( unreachable.get() > 0 ) {
			note.append( "%s of %s lights are at a hub that's out of reach right now".formatted( unreachable.get(), included ) );
		}

		if( failed.get() > 0 ) {
			if( note.length() > 0 ) {
				note.append( "; " );
			}

			note.append( "%s of %s lights didn't take the update (the hub didn't respond — try again)".formatted( failed.get(), included ) );
		}

		return note.toString();
	}

	/**
	 * Fades up to this long are a single command with transitionTime. Longer fades
	 * are stepped from here: some bulb generations (the 2017 CWS opal 600lm, the CWS
	 * globe 806lm) silently ignore multi-minute transitions, while every generation
	 * honors a short one — so the server sends an interpolated target every STEP_MS,
	 * each with a short transition, and the whole fleet fades identically.
	 */
	private static final long SINGLE_COMMAND_MAX_MS = 10_000;

	/**
	 * Steps are instant snaps every STEP_MS rather than short transitions: a bulb
	 * still finishing a transition drops the next command (the IKEA freeze bug), and
	 * the generations that ignore long transitions stretch short ones too — so they
	 * ended a 5-minute fade two thirds of the way. A couple of brightness levels
	 * every ten seconds is invisible, and snaps every generation honors.
	 */
	private static final long STEP_MS = 10_000;

	/** Stepping bounds: never faster than this (hub load), never slower than STEP_MS */
	private static final long MIN_STEP_MS = 3_000;

	/**
	 * Each brightness step glides over this long, so the bulb eases from step to step
	 * instead of snapping. Short enough that every generation honours it and finishes
	 * well before the next step arrives (even the LED1924G9, which adds about a second).
	 */
	private static final int STEP_GLIDE_MS = 1_000;

	/** Running scheduled fades by light — a manual command to the light flips its flag */
	private static final Map<String, java.util.concurrent.atomic.AtomicBoolean> _fades = new java.util.concurrent.ConcurrentHashMap<>();

	public static void cancelFade( final String deviceId ) {
		final java.util.concurrent.atomic.AtomicBoolean flag = _fades.remove( deviceId );

		if( flag != null ) {
			flag.set( true );
			logger.info( "Fade on {} cancelled by a manual command", deviceId );
		}
	}

	public static int cancelAllFades() {
		final int count = _fades.size();
		List.copyOf( _fades.keySet() ).forEach( Scenes::cancelFade );
		return count;
	}

	public static int runningFades() {
		return _fades.size();
	}

	private static void applyToLight( final String deviceId, final Device device, final Scene.LightState state, final int transitionMs, final java.util.concurrent.atomic.AtomicInteger unreachable, final java.util.concurrent.atomic.AtomicInteger failed ) {
		final String hub = Hub.hubAddressForDevice( deviceId );

		if( hub == null || Hub.hubDown( hub ) ) {
			unreachable.incrementAndGet();
			return;
		}

		final java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean();

		if( transitionMs > SINGLE_COMMAND_MAX_MS ) {
			_fades.put( deviceId, cancelled );
		}

		try {
			applyToLight( deviceId, device, state, transitionMs, cancelled, unreachable, failed );
		}
		finally {
			_fades.remove( deviceId, cancelled );
		}
	}

	private static void applyToLight( final String deviceId, final Device device, final Scene.LightState requested, final int transitionMs, final java.util.concurrent.atomic.AtomicBoolean cancelled, final java.util.concurrent.atomic.AtomicInteger unreachable, final java.util.concurrent.atomic.AtomicInteger failed ) {

		// A scene entry without a level, for a dimmable bulb that's off and owed a brightness
		// (an effect or fade-to-off left it at minimum): that owed brightness is the level to
		// arrive at, so a fade-in doesn't stay at minimum and the debt doesn't outlive it
		final Integer owed = Hub.pendingLevelRestore( deviceId );
		final Scene.LightState state = requested.lightLevel() == null && owed != null && !Boolean.FALSE.equals( requested.isOn() ) && device != null && device.dimmable() && !device.on()
				? new Scene.LightState( requested.isOn(), owed, requested.colorTemperature(), requested.colorHue(), requested.colorSaturation() )
				: requested;

		final boolean fading = transitionMs > 0;
		final boolean stepped = transitionMs > SINGLE_COMMAND_MAX_MS && device != null && device.attributes() != null;
		final boolean currentlyOn = device != null && device.on();
		final Integer transition = fading ? transitionMs : null;

		try {
			if( Boolean.FALSE.equals( state.isOn() ) ) {
				if( fading && currentlyOn && device.dimmable() ) {
					// Fade down to minimum over the duration, then switch off invisibly —
					// and remember the brightness owed for the next turn-on
					if( stepped ) {
						try {
							steppedFade( deviceId, device, new Scene.LightState( true, 1, null, null, null ), transitionMs, cancelled );
						}
						catch( final InterruptedException e ) {
							throw e;
						}
						catch( final Exception e ) {
							// The last step to minimum didn't land; switching off still finishes the job
							logger.info( "Fade of {} to minimum ended short ({}), switching it off anyway", deviceId, e.toString() );
						}
					}
					else {
						Hub.setAttributesQuietly( deviceId, Map.of( "lightLevel", 1 ), transitionMs );
						Thread.sleep( transitionMs + 500 );
					}

					if( cancelled.get() ) {
						return;
					}

					Hub.setAttributesQuietly( deviceId, Map.of( "isOn", false ), null );

					if( device.attributes().lightLevel() != null ) {
						Hub.registerPendingLevelRestore( deviceId, device.attributes().lightLevel() );
					}
				}
				else {
					Hub.setAttributesQuietly( deviceId, Map.of( "isOn", false ), null );
				}

				return;
			}

			// Successive patches to the same bulb get a little air between them —
			// the hub answers back-to-back updates to one device with transient errors
			Device from = device;

			if( !currentlyOn ) {
				final boolean dimmable = device != null && device.dimmable();

				if( dimmable && state.lightLevel() != null ) {
					// We set the level ourselves right after, so don't repay a brightness an
					// effect or a fade-to-off left owed: that flashed the bulb at the old
					// level first. The debt is settled once the scene's level has been sent.
					Hub.wake( deviceId );
				}
				else {
					Hub.setAttributesQuietly( deviceId, Map.of( "isOn", true ), null );
				}

				// Without a level to fade up to, there's no point starting from darkness
				if( fading && dimmable && state.lightLevel() != null ) {
					// Wake at minimum so the fade-in starts from darkness, not the remembered level
					Thread.sleep( PATCH_SPACING_MS );
					Hub.setAttributesQuietly( deviceId, Map.of( "lightLevel", 1 ), 0 );
					from = withLevel( device, 1 );
				}
			}

			if( stepped ) {
				steppedFade( deviceId, from, state, transitionMs, cancelled );

				if( state.lightLevel() != null && !cancelled.get() ) {
					Hub.discardPendingLevelRestore( deviceId );
				}

				return;
			}

			if( state.lightLevel() != null ) {
				Thread.sleep( PATCH_SPACING_MS );
				Hub.setAttributesQuietly( deviceId, Map.of( "lightLevel", state.lightLevel() ), transition );
				Hub.discardPendingLevelRestore( deviceId );
			}

			if( state.colorTemperature() != null ) {
				Thread.sleep( PATCH_SPACING_MS );
				Hub.setAttributesQuietly( deviceId, Map.of( "colorTemperature", state.colorTemperature() ), transition );
			}

			if( state.colorHue() != null && state.colorSaturation() != null ) {
				Thread.sleep( PATCH_SPACING_MS );
				Hub.setAttributesQuietly( deviceId, Map.of( "colorHue", state.colorHue(), "colorSaturation", state.colorSaturation() ), transition );
			}
		}
		catch( final InterruptedException e ) {
			Thread.currentThread().interrupt();
			failed.incrementAndGet();
		}
		catch( final Exception e ) {
			logger.warn( "Scene update of {} failed: {}", deviceId, e.toString() );
			failed.incrementAndGet();
		}
	}

	/**
	 * Walks a bulb from its current state to the target in STEP_MS increments on a
	 * wall-clock schedule, each step a short transition the bulb finishes before the
	 * next arrives (no snap-completed transitions, no blinks).
	 */
	private static void steppedFade( final String deviceId, final Device from, final Scene.LightState to, final int durationMs, final java.util.concurrent.atomic.AtomicBoolean cancelled ) throws Exception {
		final Device.Attributes a = from.attributes();
		final long start = System.currentTimeMillis();

		final Integer level0 = from.dimmable() && a.lightLevel() != null ? a.lightLevel() : null;

		// The hub keeps reporting the INACTIVE mode's last values: a bulb showing white
		// still reports whatever hue it last showed (and vice versa). Only the active
		// mode's values say what the bulb looks like right now.
		final boolean startsInColor = from.inColorMode() && a.colorHue() != null && a.colorSaturation() != null;
		final Integer temp0 = !from.inColorMode() ? a.colorTemperature() : null;

		double[] hs0 = null;

		if( startsInColor ) {
			hs0 = new double[] { a.colorHue(), Math.clamp( a.colorSaturation(), 0d, 1d ) };
		}
		else if( a.colorTemperature() != null ) {
			hs0 = home.dirigera.ColorMath.kelvinToHueSat( a.colorTemperature() );
		}

		// Where the colour goes. A colour target fades in hue/saturation. A white target
		// from a bulb showing colour also fades in hue/saturation, toward the colour of
		// that white, and the last step switches it into temperature mode.
		final boolean colorTarget = to.colorHue() != null && to.colorSaturation() != null;
		final boolean whiteTarget = to.colorTemperature() != null;
		final boolean fadeInColorSpace = from.supportsColor() && ( colorTarget || ( whiteTarget && startsInColor ) );

		final double[] hs1 = colorTarget
				? new double[] { to.colorHue(), Math.clamp( to.colorSaturation(), 0d, 1d ) }
				: whiteTarget ? home.dirigera.ColorMath.kelvinToHueSat( to.colorTemperature() ) : null;

		// Aim for one brightness level (or ~2° of hue, or 50 K) per step, which is
		// imperceptible, within the MIN_STEP_MS..STEP_MS bounds
		double change = 1;

		if( to.lightLevel() != null && level0 != null ) {
			change = Math.max( change, Math.abs( to.lightLevel() - level0 ) );
		}

		if( fadeInColorSpace && hs0 != null && hs1 != null ) {
			change = Math.max( change, Math.abs( shortestArc( hs0[0], hs1[0] ) ) / 2 );
			change = Math.max( change, Math.abs( hs1[1] - hs0[1] ) * 50 );
		}
		else if( whiteTarget && temp0 != null ) {
			change = Math.max( change, Math.abs( to.colorTemperature() - temp0 ) / 50.0 );
		}

		final int minSteps = (int)Math.max( 1, Math.ceil( durationMs / (double)STEP_MS ) );
		final int maxSteps = (int)Math.max( 1, durationMs / MIN_STEP_MS );
		final int steps = (int)Math.clamp( Math.round( change ), minSteps, Math.max( minSteps, maxSteps ) );

		for( int i = 1; i <= steps; i++ ) {
			final double f = i / (double)steps;
			final boolean last = i == steps;
			final long due = start + (long)( f * durationMs );
			final long wait = due - System.currentTimeMillis();

			if( wait > 0 ) {
				Thread.sleep( wait );
			}

			if( cancelled.get() ) {
				return;
			}

			// A step the hub drops is caught up by the next one; only a failed last step
			// leaves the bulb short of the target, and the caller hears about that one
			Exception failure = null;

			try {
				if( fadeInColorSpace && hs1 != null ) {

					if( last && !colorTarget && from.supportsColorTemperature() ) {
						Hub.setAttributesQuietly( deviceId, Map.of( "colorTemperature", to.colorTemperature() ), 0 );
					}
					else {
						final double hue = hs0 == null ? hs1[0] : hs0[0] + shortestArc( hs0[0], hs1[0] ) * f;
						final double sat = hs0 == null ? hs1[1] : hs0[1] + ( hs1[1] - hs0[1] ) * f;
						Hub.setAttributesQuietly( deviceId, Map.of( "colorHue", ( ( hue % 360 ) + 360 ) % 360, "colorSaturation", Math.clamp( sat, 0d, 1d ) ), 0 );
					}
				}
				else if( whiteTarget && from.supportsColorTemperature() ) {
					final int kelvin = temp0 == null ? to.colorTemperature() : (int)Math.round( temp0 + ( to.colorTemperature() - temp0 ) * f );
					Hub.setAttributesQuietly( deviceId, Map.of( "colorTemperature", kelvin ), 0 );
				}
			}
			catch( final Exception e ) {
				failure = e;
			}

			// Brightness last, as a short glide the bulb finishes before the next step
			if( to.lightLevel() != null && from.dimmable() ) {
				Thread.sleep( PATCH_SPACING_MS );
				final int level = level0 == null ? to.lightLevel() : (int)Math.round( level0 + ( to.lightLevel() - level0 ) * f );

				try {
					Hub.setAttributesQuietly( deviceId, Map.of( "lightLevel", Math.clamp( level, 1, 100 ) ), STEP_GLIDE_MS );
				}
				catch( final Exception e ) {
					failure = e;
				}
			}

			if( failure != null ) {
				if( last ) {
					throw failure;
				}

				logger.info( "Fade step {}/{} on {} didn't land ({}); the next step catches up", i, steps, deviceId, failure.toString() );
			}
		}
	}

	private static double shortestArc( final double fromHue, final double toHue ) {
		double delta = ( ( toHue - fromHue ) % 360 + 540 ) % 360 - 180;
		return delta;
	}

	private static Device withLevel( final Device device, final int level ) {
		final Device.Attributes a = device.attributes();
		return new Device( device.id(), device.type(), device.deviceType(), device.isReachable(), device.isHidden(),
				new Device.Attributes( a.customName(), a.model(), true, level, a.colorMode(), a.colorTemperature(), a.colorTemperatureMin(), a.colorTemperatureMax(), a.colorHue(), a.colorSaturation() ),
				device.room(), device.capabilities() );
	}

	private static final long PATCH_SPACING_MS = 120;

	private static void save() {
		try {
			Files.createDirectories( Hub.configDirectory() );
			Files.writeString( scenesFile(), gson.toJson( _scenes ) );
		}
		catch( final IOException e ) {
			throw new UncheckedIOException( "Could not write " + scenesFile(), e );
		}
	}

	static String slugify( final String name ) {
		String slug = name.toLowerCase().replaceAll( "[^a-z0-9áðéíóúýþæö]+", "-" );
		slug = slug.replaceAll( "^-+|-+$", "" );
		return slug.isEmpty() ? "scene" : slug;
	}

	private static Path scenesFile() {
		return Hub.configDirectory().resolve( "scenes.json" );
	}
}
