package home.components;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.Gson;
import ng.appserver.NGContext;

import app.HomeComponent;
import home.Hub;
import home.dirigera.Device;

/**
 * The apartment floor plan as a control surface: a schematic SVG traced from the
 * architect's drawing (regions defined in woresources/floorplan.json, mm
 * coordinates), each region filled with its hub room's live light state.
 * Clicking a mapped region opens a control panel wired to the /api routes.
 */

public class FloorPage extends HomeComponent {

	private static final Gson gson = new Gson();

	/**
	 * @param hubRoom the hub room's name, as a readable label and the fallback match
	 * @param hubRoomId the hub room's id, matched first, so renaming the room doesn't unmap the region (a re-paired hub hands out new ids, when the name still matches)
	 */
	public record Region( String id, String name, String hubRoom, String hubRoomId, List<List<Double>> polygon, List<Double> label, Integer labelSize ) {}

	record FloorPlan( List<Region> regions ) {}

	public Region currentRegion;
	public Device currentLight;

	private FloorPlan _plan;
	private Map<String, Hub.RoomGroup> _groupsByName;
	private Map<String, Hub.RoomGroup> _groupsById;

	public FloorPage( NGContext context ) {
		super( context );
	}

	public List<Region> regions() {
		if( _plan == null ) {
			final byte[] bytes = application().resourceManager().obtainAppResource( "app", "floorplan.json" ).orElseThrow().bytes();
			_plan = gson.fromJson( new String( bytes, StandardCharsets.UTF_8 ), FloorPlan.class );
		}

		return _plan.regions();
	}

	private Map<String, Hub.RoomGroup> groupsByName() {
		if( _groupsByName == null ) {
			_groupsByName = new HashMap<>();
			_groupsById = new HashMap<>();

			if( Hub.configured() ) {
				for( final Hub.RoomGroup group : Hub.roomGroups() ) {
					_groupsByName.put( group.name(), group );
					_groupsById.put( group.id(), group );
				}
			}
		}

		return _groupsByName;
	}

	private Hub.RoomGroup currentGroup() {
		final Map<String, Hub.RoomGroup> byName = groupsByName();
		final Hub.RoomGroup byId = currentRegion.hubRoomId() != null ? _groupsById.get( currentRegion.hubRoomId() ) : null;

		if( byId != null ) {
			return byId;
		}

		return currentRegion.hubRoom() != null ? byName.get( currentRegion.hubRoom() ) : null;
	}

	public String currentPoints() {
		final StringBuilder sb = new StringBuilder();

		for( final List<Double> point : currentRegion.polygon() ) {
			if( sb.length() > 0 ) {
				sb.append( ' ' );
			}

			sb.append( point.get( 0 ).intValue() ).append( ',' ).append( point.get( 1 ).intValue() );
		}

		return sb.toString();
	}

	public String currentCss() {
		final Hub.RoomGroup group = currentGroup();

		if( group == null ) {
			return "region unmapped";
		}

		return group.anyOn() ? "region mapped on" : "region mapped";
	}

	/**
	 * @return The region's fill: dark when off/unmapped, otherwise the color the room's
	 * lit bulbs are actually showing — real hue for color mode, the blackbody color of
	 * the Kelvin value for white mode — dimmed with the bulb's brightness
	 */
	public String currentFill() {
		return home.LightDisplay.roomFill( currentGroup() );
	}

	public String currentLabelX() {
		return String.valueOf( currentRegion.label().get( 0 ).intValue() );
	}

	public String currentLabelY() {
		return String.valueOf( currentRegion.label().get( 1 ).intValue() );
	}

	/**
	 * @return An inline font-size for regions too narrow for the default label size
	 */
	public String currentLabelStyle() {
		return currentRegion.labelSize() != null ? "font-size: " + currentRegion.labelSize() + "px" : "";
	}

	public String currentRoomId() {
		final Hub.RoomGroup group = currentGroup();
		return group != null ? group.id() : "";
	}

	/**
	 * @return The selected region's lights, for the panel's list (empty for unmapped regions)
	 */
	public List<Device> currentRegionLights() {
		final Hub.RoomGroup group = currentGroup();
		return group != null ? group.lights() : List.of();
	}

	public String currentLightRowClass() {
		return home.LightDisplay.cssClass( currentLight );
	}

	public String currentLightBulbStyle() {
		return home.LightDisplay.bulbStyle( currentLight );
	}

	public String currentLightToggleJS() {
		return "event.stopPropagation(); hc.toggle('%s')".formatted( currentLight.id() );
	}

	public String currentLightMeta() {
		return home.LightDisplay.meta( currentLight );
	}

	public String currentRoomCyclable() {
		final Hub.RoomGroup group = currentGroup();
		return group != null && group.lights().stream().filter( Device::supportsColor ).count() >= 2 ? "true" : "false";
	}

	public String currentRoomRenamable() {
		final Hub.RoomGroup group = currentGroup();
		return group != null && !"none".equals( group.id() ) ? "true" : "false";
	}

	public int currentLightLevel() {
		return home.LightDisplay.level( currentLight );
	}

	public int currentLightTemperature() {
		return home.LightDisplay.kelvin( currentLight );
	}

	public int currentLightWarmest() {
		return currentLight.warmestTemperature();
	}

	public int currentLightColdest() {
		return currentLight.coldestTemperature();
	}

	public String currentLightColorHex() {
		return home.LightDisplay.colorHex( currentLight );
	}

	public String currentHasColor() {
		final Hub.RoomGroup group = currentGroup();
		return group != null && group.lights().stream().anyMatch( Device::supportsColor ) ? "true" : "false";
	}
}
