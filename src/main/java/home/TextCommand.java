package home;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.function.BiPredicate;

import home.dirigera.Device;

/**
 * "on kitchen" / "off desk lamp" style commands from plain-text clients (the Macintosh SE chat relay),
 * for POST /api/command. The target is matched against room names first, then light names: an exact
 * match wins, otherwise a single name starting with or containing the target. Matching ignores case,
 * a leading "the" and Icelandic letters/accents ("eldhus" finds "Eldhús", "skrifbord" finds "Skrifborðslampi"),
 * since the client may not be able to type them. "all"/"everything" means every light.
 */

public class TextCommand {

	public record Result( boolean ok, String message ) {}

	public static Result run( final String action, final String target ) {
		final Boolean on = switch( action == null ? "" : action.trim().toLowerCase( Locale.ROOT ) ) {
			case "on" -> true;
			case "off" -> false;
			default -> null;
		};

		if( on == null ) {
			return new Result( false, "Unknown action '%s', use on or off".formatted( action ) );
		}

		final String wanted = fold( target ).replaceFirst( "^the ", "" ).trim();

		if( wanted.isEmpty() ) {
			return new Result( false, "Which light or room?" );
		}

		final List<Hub.RoomGroup> rooms = Hub.roomGroups( Hub.lightsSnapshot( 3000 ) );

		if( wanted.equals( "all" ) || wanted.equals( "everything" ) || wanted.equals( "all lights" ) ) {
			Hub.turnAll( on );
			final long count = rooms.stream().mapToLong( room -> room.lights().size() ).sum();
			return new Result( true, "All %d lights %s".formatted( count, onOff( on ) ) );
		}

		final List<Device> lights = rooms.stream().flatMap( room -> room.lights().stream() ).toList();

		// Exact names beat prefixes beat substrings; at each level a room beats a light
		for( final BiPredicate<String, String> test : List.<BiPredicate<String, String>>of( String::equals, String::startsWith, String::contains ) ) {
			final List<Hub.RoomGroup> roomHits = rooms.stream().filter( room -> test.test( fold( room.name() ), wanted ) ).toList();
			final List<Device> lightHits = lights.stream().filter( light -> test.test( fold( light.name() ), wanted ) ).toList();

			if( roomHits.size() == 1 ) {
				return switchLights( roomHits.getFirst().name(), roomHits.getFirst().lights(), on );
			}

			if( roomHits.isEmpty() && lightHits.size() == 1 ) {
				return switchLights( lightHits.getFirst().name(), List.of( lightHits.getFirst() ), on );
			}

			if( roomHits.size() + lightHits.size() > 1 ) {
				final List<String> candidates = java.util.stream.Stream.concat( roomHits.stream().map( Hub.RoomGroup::name ), lightHits.stream().map( Device::name ) ).distinct().toList();

				if( candidates.size() == 1 ) {
					// One name shared by several rooms or lights: switch them all
					final List<Device> all = java.util.stream.Stream.concat( roomHits.stream().flatMap( room -> room.lights().stream() ), lightHits.stream() ).distinct().toList();
					return switchLights( candidates.getFirst(), all, on );
				}

				return new Result( false, "'%s' could be: %s".formatted( target.trim(), String.join( ", ", candidates ) ) );
			}
		}

		return new Result( false, "No light or room matching '%s'".formatted( target.trim() ) );
	}

	private static Result switchLights( final String name, final List<Device> lights, final boolean on ) {
		final List<Device> reachable = lights.stream().filter( Device::reachable ).toList();

		if( reachable.isEmpty() ) {
			return new Result( false, "%s: not reachable".formatted( name ) );
		}

		Hub.applyBatch( new Hub.Batch( reachable.stream().map( Device::id ).toList(), on, null, null, null, null ) );

		final int unreachable = lights.size() - reachable.size();
		final String what = lights.size() == 1 ? onOff( on ) : "%d light%s %s".formatted( reachable.size(), reachable.size() == 1 ? "" : "s", onOff( on ) );
		return new Result( true, "%s: %s%s".formatted( name, what, unreachable > 0 ? " (%d unreachable)".formatted( unreachable ) : "" ) );
	}

	/**
	 * Lowercase ASCII-ish form for matching: Icelandic letters spelled out, accents dropped, whitespace collapsed
	 */
	static String fold( final String s ) {
		if( s == null ) {
			return "";
		}

		final String spelled = s.toLowerCase( Locale.ROOT )
				.replace( "ð", "d" )
				.replace( "þ", "th" )
				.replace( "æ", "ae" )
				.replace( "ø", "o" );

		return Normalizer.normalize( spelled, Normalizer.Form.NFD )
				.replaceAll( "\\p{M}", "" )
				.replaceAll( "\\s+", " " )
				.trim();
	}

	private static String onOff( final boolean on ) {
		return on ? "on" : "off";
	}
}
