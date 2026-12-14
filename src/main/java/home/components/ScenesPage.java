package home.components;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import ng.appserver.NGActionResults;
import ng.appserver.NGContext;

import app.HomeComponent;
import home.Hub;
import home.Scene;
import home.Scenes;
import home.dirigera.Device;

/**
 * Managing scenes: a table with a row per scene and a column per light (grouped by
 * room), each cell showing what the scene does to that light. Apply, edit, update,
 * rename or delete a scene, or capture the current state of all lights as a new one. Every action redirects back here
 * (post/redirect/get), with errors passed along as a session flash message.
 */

public class ScenesPage extends HomeComponent {

	public Scene currentScene;
	public Hub.RoomGroup currentRoom;
	public Device currentLight;

	private List<Hub.RoomGroup> _rooms;
	private Set<String> _firstInRoom;
	public String newSceneName;

	public ScenesPage( NGContext context ) {
		super( context );
	}

	public List<Scene> scenes() {
		return Scenes.all();
	}

	public boolean hasScenes() {
		return !scenes().isEmpty();
	}

	public boolean hasNoScenes() {
		return scenes().isEmpty();
	}

	public String currentSceneEditURL() {
		return "/scene?s=" + java.net.URLEncoder.encode( currentScene.slug(), java.nio.charset.StandardCharsets.UTF_8 );
	}

	// The table's columns: every light we can see, by room

	public List<Hub.RoomGroup> rooms() {
		if( _rooms == null ) {
			try {
				_rooms = Hub.roomGroups( Hub.lightsSnapshot( 3000 ) ).stream().filter( room -> !room.lights().isEmpty() ).toList();
			}
			catch( final Exception e ) {
				_rooms = List.of();
			}
		}

		return _rooms;
	}

	public List<Device> lights() {
		return rooms().stream().flatMap( room -> room.lights().stream() ).toList();
	}

	public int currentRoomColspan() {
		return currentRoom.lights().size();
	}

	/**
	 * @return "first" on a room's first column, for the divider between rooms
	 */
	public String currentLightColumnClass() {
		if( _firstInRoom == null ) {
			_firstInRoom = new HashSet<>();
			rooms().forEach( room -> _firstInRoom.add( room.lights().getFirst().id() ) );
		}

		return _firstInRoom.contains( currentLight.id() ) ? "first" : "";
	}

	public String currentLightHeaderClass() {
		return ( "lname " + currentLightColumnClass() ).trim();
	}

	// Cells: what currentScene does to currentLight

	private Scene.LightState currentState() {
		final Map<String, Scene.LightState> states = currentScene.states();
		return states != null ? states.get( currentLight.id() ) : null;
	}

	public String currentCellClass() {
		final Scene.LightState state = currentState();
		final String kind = state == null ? "asis" : Boolean.TRUE.equals( state.isOn() ) ? "on" : "off";
		return ( "cell " + kind + " " + currentLightColumnClass() ).trim();
	}

	public String currentCellStyle() {
		final Scene.LightState state = currentState();
		return state != null && Boolean.TRUE.equals( state.isOn() ) ? swatchStyle( state ) : "";
	}

	/**
	 * @return The brightness shown under the swatch (empty when the light is off, left as is or not dimmable)
	 */
	public String currentCellLevel() {
		final Scene.LightState state = currentState();
		return state != null && Boolean.TRUE.equals( state.isOn() ) && state.lightLevel() != null ? String.valueOf( state.lightLevel() ) : "";
	}

	public String currentCellTitle() {
		final Scene.LightState state = currentState();
		final String what;

		if( state == null ) {
			what = "left as it is";
		}
		else if( !Boolean.TRUE.equals( state.isOn() ) ) {
			what = "off";
		}
		else {
			final StringBuilder sb = new StringBuilder( "on" );

			if( state.lightLevel() != null ) {
				sb.append( ", " ).append( state.lightLevel() ).append( '%' );
			}

			if( state.colorTemperature() != null ) {
				sb.append( ", " ).append( state.colorTemperature() ).append( " K" );
			}
			else if( state.colorHue() != null ) {
				sb.append( ", color" );
			}

			what = sb.toString();
		}

		return "%s: %s".formatted( currentLight.name(), what );
	}

	/**
	 * @return How many of the scene's lights aren't columns here (their hub is out of reach)
	 */
	public int currentSceneHiddenCount() {
		if( currentScene.states() == null ) {
			return 0;
		}

		final Set<String> visible = new HashSet<>();
		lights().forEach( light -> visible.add( light.id() ) );
		return (int)currentScene.states().keySet().stream().filter( id -> !visible.contains( id ) ).count();
	}

	public boolean currentSceneHasHidden() {
		return currentSceneHiddenCount() > 0;
	}

	public String currentSceneHiddenTitle() {
		return "%d of this scene's lights are on a hub that's out of reach right now".formatted( currentSceneHiddenCount() );
	}

	/**
	 * @return The cell's dot in the light's color (brightness is the number under it). Colors are drawn
	 * vivid; whites are drawn pale (cream when warm, white when cool), so a warm white never reads as orange.
	 */
	private static String swatchStyle( final Scene.LightState state ) {
		final float hue;
		final float saturation;

		if( state.colorHue() != null && state.colorSaturation() != null ) {
			hue = (float)( state.colorHue() / 360d );
			saturation = (float)Math.clamp( state.colorSaturation(), 0d, 1d );
		}
		else {
			final double[] hs = home.dirigera.ColorMath.kelvinToHueSat( state.colorTemperature() != null ? state.colorTemperature() : 2700 );
			hue = (float)( hs[0] / 360d );
			saturation = (float)( hs[1] * WHITE_SATURATION );
		}

		final int rgb = java.awt.Color.HSBtoRGB( hue, saturation, 1f ) & 0xffffff;
		return "background: #%06x".formatted( rgb );
	}

	/** How much of a white's blackbody tint is kept when drawing it: enough to tell warm from cool, not so much it looks like a color */
	private static final double WHITE_SATURATION = 0.4;

	public NGActionResults captureScene() {
		if( newSceneName == null || newSceneName.isBlank() ) {
			flashError( "Give the scene a name first" );
			return redirectTo( "/scenes" );
		}

		try {
			Scenes.captureCurrent( newSceneName.trim() );
		}
		catch( final Exception e ) {
			flashError( e.getMessage() );
		}

		return redirectTo( "/scenes" );
	}

	public NGActionResults applyCurrentScene() {
		try {
			final String note = Scenes.apply( currentScene.slug() );

			if( note != null ) {
				flashError( note );
			}
		}
		catch( final Exception e ) {
			flashError( e.getMessage() );
		}

		return redirectTo( "/scenes" );
	}

	/**
	 * Re-captures the current state of the lights into this scene, keeping its name —
	 * the way to "edit" a scene: arrange the lights, then update.
	 */
	public NGActionResults updateCurrentScene() {
		try {
			Scenes.updateFromCurrent( currentScene.slug() );
			flashError( "\"%s\" updated from the current state of the lights".formatted( currentScene.name() ) );
		}
		catch( final Exception e ) {
			flashError( e.getMessage() );
		}

		return redirectTo( "/scenes" );
	}

	public String currentSceneRenameJS() {
		final String escaped = currentScene.name().replace( "\\", "\\\\" ).replace( "'", "\\'" );
		return "hc.renameScene('%s', '%s'); return false".formatted( currentScene.slug(), escaped );
	}

	public NGActionResults deleteCurrentScene() {
		try {
			Scenes.delete( currentScene.slug() );
		}
		catch( final IllegalArgumentException e ) {
			flashError( "\"%s\" wasn't deleted: %s".formatted( currentScene.name(), e.getMessage() ) );
		}

		return redirectTo( "/scenes" );
	}
}
