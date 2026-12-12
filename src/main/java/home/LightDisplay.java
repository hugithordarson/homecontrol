package home;

import home.dirigera.ColorMath;
import home.dirigera.Device;

/**
 * How a light and a room look on the Lights and Floor pages: CSS class, bulb tint,
 * the one-line summary and the values the selection panel seeds its controls from.
 * Shared by the rendered pages and the live feed (LiveFeed), so a pushed update
 * draws a light exactly as a page load would.
 */

public class LightDisplay {

	/**
	 * Shown on the warmth slider for a bulb that reports no temperature
	 */
	private static final int DEFAULT_KELVIN = 2700;

	public static String cssClass( final Device light ) {
		return "light" + (light.on() ? " on" : "") + (light.reachable() ? "" : " unreachable");
	}

	public static int level( final Device light ) {
		final Integer level = light.attributes() != null ? light.attributes().lightLevel() : null;
		return level != null ? level : 100;
	}

	public static int kelvin( final Device light ) {
		final Integer kelvin = light.attributes() != null ? light.attributes().colorTemperature() : null;
		return kelvin != null ? kelvin : DEFAULT_KELVIN;
	}

	/**
	 * @return The bulb's hue/saturation at full brightness, as #rrggbb (for the color picker)
	 */
	public static String colorHex( final Device light ) {
		final Device.Attributes attributes = light.attributes();
		final double hue = attributes != null && attributes.colorHue() != null ? attributes.colorHue() : 0;
		final double saturation = attributes != null && attributes.colorSaturation() != null ? Math.clamp( attributes.colorSaturation(), 0d, 1d ) : 0;
		return hex( hue, saturation, 1f );
	}

	/**
	 * @return The bulb icon tinted with the bulb's actual color when it's lit in color mode
	 */
	public static String bulbStyle( final Device light ) {
		return light.on() && light.inColorMode() ? "color: " + colorHex( light ) : "";
	}

	/**
	 * @return A one-line state summary: brightness plus color or temperature
	 */
	public static String meta( final Device light ) {
		if( !light.reachable() ) {
			return "unreachable";
		}

		if( !light.on() ) {
			return "off";
		}

		final StringBuilder sb = new StringBuilder();
		final Integer level = light.attributes() != null ? light.attributes().lightLevel() : null;

		if( light.dimmable() && level != null ) {
			sb.append( level ).append( '%' );
		}

		if( light.inColorMode() ) {
			sb.append( " · color" );
		}
		else if( light.supportsColorTemperature() ) {
			final Integer kelvin = light.attributes() != null ? light.attributes().colorTemperature() : null;

			// Some bulbs (seen on a KAJPLATS) stop reporting their temperature to the hub; don't present our slider default as a reading
			sb.append( " · " ).append( kelvin != null ? kelvin + " K" : "white" );
		}

		return sb.toString();
	}

	/**
	 * @return A floor plan region's fill: dark when off/unmapped, otherwise the color the room's
	 * lit bulbs are actually showing — real hue for color mode, the blackbody color of
	 * the Kelvin value for white mode — dimmed with the bulb's brightness
	 */
	public static String roomFill( final Hub.RoomGroup group ) {
		if( group == null ) {
			return "#171a1f";
		}

		if( !group.anyOn() ) {
			return "#20242c";
		}

		for( final Device light : group.lights() ) {
			if( !light.on() || light.attributes() == null ) {
				continue;
			}

			final Device.Attributes a = light.attributes();
			final Integer level = a.lightLevel();
			final float brightness = 0.45f + 0.4f * (level != null ? level : 100) / 100f;

			if( light.inColorMode() && a.colorHue() != null && a.colorSaturation() != null ) {
				return hex( a.colorHue(), Math.clamp( a.colorSaturation(), 0d, 1d ), brightness );
			}

			if( a.colorTemperature() != null ) {
				final double[] hs = ColorMath.kelvinToHueSat( a.colorTemperature() );
				return hex( hs[0], hs[1], brightness );
			}
		}

		return "#6b5327";
	}

	private static String hex( final double hue, final double saturation, final float brightness ) {
		final int rgb = java.awt.Color.HSBtoRGB( (float)(hue / 360d), (float)saturation, brightness );
		return "#%06x".formatted( rgb & 0xffffff );
	}
}
