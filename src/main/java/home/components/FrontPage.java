package home.components;

import java.util.List;

import ng.appserver.NGContext;

import app.HomeComponent;
import home.Hub;
import home.Scene;
import home.Scenes;
import home.dirigera.Device;

/**
 * The dashboard: every light grouped by room, as a selection surface. Tapping a
 * light (or a room name, for all its lights) selects it; the panel at the bottom
 * controls the whole selection through one /api/batch request. Palette chips can
 * be tapped (apply to selection) or dragged onto any light or room.
 */

public class FrontPage extends HomeComponent {

	public Hub.RoomGroup currentRoom;
	public Device currentLight;
	public Scene currentScene;
	public String currentWarning;

	private List<Hub.RoomGroup> _rooms;
	private String _hubError;
	private boolean _loaded;

	public FrontPage( NGContext context ) {
		super( context );
	}

	public boolean configured() {
		return Hub.configured();
	}

	public boolean notConfigured() {
		return !configured();
	}

	public List<Hub.RoomGroup> rooms() {
		if( !_loaded ) {
			_loaded = true;

			try {
				_rooms = Hub.roomGroups();
			}
			catch( final Exception e ) {
				_hubError = e.getMessage();
				_rooms = List.of();
			}
		}

		return _rooms;
	}

	public String hubError() {
		rooms();
		return _hubError;
	}

	public boolean hasHubError() {
		return configured() && hubError() != null;
	}

	public List<String> fetchWarnings() {
		rooms();
		return Hub.fetchErrors();
	}

	public boolean hasFetchWarnings() {
		return configured() && !fetchWarnings().isEmpty();
	}

	public boolean multipleHubs() {
		return Hub.hubs().size() > 1;
	}

	// Scenes

	public List<Scene> scenes() {
		return Scenes.all();
	}

	public boolean hasScenes() {
		return !scenes().isEmpty();
	}

	public String currentSceneApplyJS() {
		return "hc.scene('%s')".formatted( currentScene.slug() );
	}

	public boolean currentSceneAway() {
		final List<String> hubs = currentScene.hubs();

		if( hubs == null || hubs.isEmpty() ) {
			return false;
		}

		return hubs.stream().allMatch( Hub::hubDown );
	}

	public String currentSceneClass() {
		return currentSceneAway() ? "scene away" : "scene";
	}

	public String currentSceneTitle() {
		return currentSceneAway() ? "This scene's lights are at the other location" : "";
	}

	// Rooms

	public String currentRoomOnJS() {
		return "hc.room('%s', 'on')".formatted( currentRoom.id() );
	}

	public String currentRoomOffJS() {
		return "hc.room('%s', 'off')".formatted( currentRoom.id() );
	}

	public String currentRoomRenamable() {
		return "none".equals( currentRoom.id() ) ? "false" : "true";
	}

	public String currentRoomCyclable() {
		return currentRoom.lights().stream().filter( Device::supportsColor ).count() >= 2 ? "true" : "false";
	}

	// Lights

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

	public String currentLightClass() {
		return home.LightDisplay.cssClass( currentLight );
	}

	/**
	 * @return The bulb's color as hex at full brightness (color bulbs), for the swatch and the bulb icon
	 */
	public String currentLightColorHex() {
		return home.LightDisplay.colorHex( currentLight );
	}

	/**
	 * @return The bulb icon tinted with the bulb's actual color when it's lit in color mode
	 */
	public String currentLightBulbStyle() {
		return home.LightDisplay.bulbStyle( currentLight );
	}

	public String currentLightToggleJS() {
		return "event.stopPropagation(); hc.toggle('%s')".formatted( currentLight.id() );
	}

	/**
	 * @return A one-line state summary: brightness plus color or temperature
	 */
	public String currentLightMeta() {
		return home.LightDisplay.meta( currentLight );
	}

}
