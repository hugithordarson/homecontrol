package home.components;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.google.gson.Gson;

import ng.appserver.NGContext;

import app.HomeComponent;
import home.Hub;
import home.Scene;
import home.Scenes;
import home.dirigera.Device;

/**
 * Editing one scene light by light, at /scene?s=[slug]. Shows every light grouped by
 * room with the state the scene puts it in (a swatch plus controls); edits are saved
 * per light through /api/scene-light as they're made, and optionally mirrored on the
 * real bulbs. The page itself is drawn by script from editorJSON.
 */

public class SceneEditPage extends HomeComponent {

	private Scene _scene;
	private boolean _sceneLoaded;
	private List<Hub.RoomGroup> _rooms;
	private String _hubError;

	public SceneEditPage( NGContext context ) {
		super( context );
	}

	public Scene scene() {
		if( !_sceneLoaded ) {
			_sceneLoaded = true;
			final String slug = context().request().formValueForKey( "s" );
			_scene = slug != null ? Scenes.bySlug( slug ) : null;
		}

		return _scene;
	}

	public boolean hasScene() {
		return scene() != null;
	}

	public boolean noScene() {
		return !hasScene();
	}

	public String title() {
		return hasScene() ? scene().name() + " · Scene" : "Scene";
	}

	private List<Hub.RoomGroup> rooms() {
		if( _rooms == null ) {
			try {
				_rooms = Hub.roomGroups( Hub.lightsSnapshot( 3000 ) );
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
		return hubError() != null;
	}

	/**
	 * @return How many of the scene's lights aren't among the lights we can see right now
	 * (their hub is out of reach, or the bulb was removed). Their entries are kept as they are.
	 */
	public int missingCount() {
		final Set<String> visible = new HashSet<>();
		rooms().forEach( room -> room.lights().forEach( light -> visible.add( light.id() ) ) );
		final Map<String, Scene.LightState> states = scene().states() != null ? scene().states() : Map.of();
		return (int)states.keySet().stream().filter( id -> !visible.contains( id ) ).count();
	}

	public boolean hasMissing() {
		return missingCount() > 0;
	}

	private record EditorLight( String id, String name, boolean reachable, boolean dimmable, boolean color, boolean temp, int warm, int cold, Scene.LightState state ) {}

	private record EditorRoom( String name, List<EditorLight> lights ) {}

	private record Editor( String slug, List<EditorRoom> rooms ) {}

	/**
	 * @return Everything the page script needs: rooms, their lights' capabilities, and each light's state in the scene (null = not in the scene)
	 */
	public String editorJSON() {
		final Map<String, Scene.LightState> states = scene().states() != null ? scene().states() : Map.of();
		final List<EditorRoom> rooms = new ArrayList<>();

		for( final Hub.RoomGroup room : rooms() ) {
			final List<EditorLight> lights = room.lights()
					.stream()
					.map( ( Device light ) -> new EditorLight(
							light.id(),
							light.name(),
							light.reachable(),
							light.dimmable(),
							light.supportsColor(),
							light.supportsColorTemperature(),
							light.warmestTemperature(),
							light.coldestTemperature(),
							states.get( light.id() ) ) )
					.toList();

			rooms.add( new EditorRoom( room.name(), lights ) );
		}

		return new Gson().toJson( new Editor( scene().slug(), rooms ) );
	}
}
