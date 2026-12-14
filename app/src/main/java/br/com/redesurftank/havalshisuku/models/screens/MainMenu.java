package br.com.redesurftank.havalshisuku.models.screens;

import android.os.Handler;
import android.os.Looper;

import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;

import br.com.redesurftank.havalshisuku.managers.ServiceManager;
import br.com.redesurftank.havalshisuku.models.CarConstants;
import br.com.redesurftank.havalshisuku.models.MainUiManager;
import br.com.redesurftank.havalshisuku.models.ServiceManagerEventType;
import br.com.redesurftank.havalshisuku.models.SharedPreferencesKeys;
import br.com.redesurftank.havalshisuku.utils.HeadUnitRestarter;

public class MainMenu implements Screen {
    private ServiceManager serviceManager;

    private int currentMenuItemIndex = 0;

    private Screen previousScreen = this;

    private List<MenuItem> menuItems;

    // Car related control values, these should match the car constants in the server
    public static class EspOptions {
        public static final int ON = 1;
        public static final int OFF = 0;
        public static String getLabel(String value) {
            int val = Integer.parseInt(value);
            switch (val) {
                case 1: return "'ON'";
                case 0: return "'OFF'";
            }
            return "";
        }
    }

    public static class EvModeOptions {
        public static final int PHEV = 0;
        public static final int HEV = 1;
        public static final int EV = 3;

        public static String getLabel(String value) {
            int val = Integer.parseInt(value);
            switch (val) {
                case 0:
                    return "'Modo HEV'";
                case 1:
                    return "'Prior. EV'";
                case 3:
                    return "'Modo EV'";
            }
            return "";
        }
    }

    public static class DrivingModeOptions {
        public static final int NORMAL = 0;
        public static final int ECO = 2;
        public static final int SPORT = 1;
        public static String getLabel(String value) {
            int val = Integer.parseInt(value);
            switch (val) {
                case 0: return "'Normal'";
                case 1: return "'Sport'";
                case 2: return "'Eco'";
                case 3: return "'Neve'";
                case 4: return "'Areia'";
                case 5: return "'Lama'";
                case 11: return "'AWD'";
            }
            return "";
        }
    }

    public static class SteerModeOptions {
        public static final int COMFORT = 2;
        public static final int NORMAL = 0;
        public static final int SPORT = 1;
        public static String getLabel(String value) {
            int val = Integer.parseInt(value);
            switch (val) {
                case 2: return "'Conforto'";
                case 0: return "'Normal'";
                case 1: return "'Esportiva'";
            }
            return "";
        }
    }

    @Override
    public String getJsName() {
        return "main_menu";
    }

    @Override
    public void initialize() {

        if (this.serviceManager == null) this.serviceManager = ServiceManager.getInstance();

        if (menuItems == null) {
            Screen acControlScreen = new AcControlScreen();
            acControlScreen.setReturnScreen(this);
            Screen regenScreen = new RegenScreen();
            regenScreen.setReturnScreen(this);
            acControlScreen.initialize();
            regenScreen.initialize();
            Screen graphScreen = new GraphicsScreen();
            graphScreen.setReturnScreen(this);
            graphScreen.initialize();
            Screen mediaScreen = new MediaScreen();
            mediaScreen.setReturnScreen(this);
            mediaScreen.initialize();

            // Define menu structure and options available
            menuItems = Arrays.asList(
                    new MenuItem(
                            MenuItem.MENU_ID_ESP,
                            new MenuAction.CycleValues(Arrays.asList(EspOptions.ON, EspOptions.OFF),
                            CarConstants.CAR_DRIVE_SETTING_ESP_ENABLE)
                    ),
                    new MenuItem(
                            MenuItem.MENU_ID_EVMODE,
                            new MenuAction.CycleValues(Arrays.asList(EvModeOptions.EV, EvModeOptions.HEV, EvModeOptions.PHEV),
                            CarConstants.CAR_EV_SETTING_POWER_MODEL_CONFIG)
                    ),
                    new MenuItem(
                            MenuItem.MENU_ID_DRIVING_MODE,
                            new MenuAction.CycleValues(Arrays.asList(DrivingModeOptions.NORMAL, DrivingModeOptions.ECO, DrivingModeOptions.SPORT),
                                    CarConstants.CAR_DRIVE_SETTING_DRIVE_MODE)
                    ),
                    new MenuItem(
                            MenuItem.MENU_ID_AC_CONTROL,
                            new MenuAction.NavigateTo(acControlScreen)
                    ),
                    new MenuItem(
                            MenuItem.MENU_ID_MEDIA,
                            new MenuAction.NavigateTo(mediaScreen)
                    ),
                    new MenuItem(
                            MenuItem.MENU_ID_STEER_MODE,
                            new MenuAction.CycleValues(Arrays.asList(SteerModeOptions.COMFORT, SteerModeOptions.NORMAL, SteerModeOptions.SPORT),
                            CarConstants.CAR_DRIVE_SETTING_STEERING_WHEEL_ASSIST_MODE)
                    ),
                    new MenuItem(
                            MenuItem.MENU_ID_REGENERATION_MODE,
                            new MenuAction.NavigateTo(regenScreen)
                    ),
                    new MenuItem(
                            MenuItem.MENU_ID_STATS,
                            new MenuAction.NavigateTo(graphScreen)
                    ),
                    new MenuItem(
                            MenuItem.MENU_ID_DRYING,
                            new MenuAction.ToggleDryingMode()
                    ),
                    new MenuItem(
                            MenuItem.MENU_ID_FONT,
                            new MenuAction.CycleFont()
                    ),
                    new MenuItem(
                            MenuItem.MENU_ID_CIRCULATION,
                            new MenuAction.ToggleCycleMode()
                    ),
                    new MenuItem(
                            MenuItem.MENU_ID_RESTART,
                            new MenuAction.RestartHeadUnit()
                    )
            );
        }

        // Send update event to make sure screen is displayed
        serviceManager.dispatchServiceManagerEvent(br.com.redesurftank.havalshisuku.models.ServiceManagerEventType.UPDATE_SCREEN, this);

        // Set default initial position as middle of the menu
        String lastMenuOption = ServiceManager.getInstance().getSharedPreferences().getString(
                SharedPreferencesKeys.LAST_CLUSTER_MENU_ITEM.getKey(), "option_4");
        this.currentMenuItemIndex = IntStream.range(0, menuItems.size())
                .filter(i -> menuItems.get(i).getId().equals(lastMenuOption))
                .findFirst()
                .orElse(menuItems.size() / 2);
        serviceManager.dispatchServiceManagerEvent(ServiceManagerEventType.MENU_ITEM_NAVIGATION, menuItems.get(currentMenuItemIndex).getId());

    }

    public Screen setInitialScreen(MainUiManager uiManager) {
        String lastScreenKey = ServiceManager.getInstance().getSharedPreferences().getString(SharedPreferencesKeys.LAST_CLUSTER_SCREEN.getKey(), "main_menu");
        Screen lastScreen = this;
        if (!lastScreenKey.equals("main_menu")) {
            lastScreen = ((MenuAction.NavigateTo)menuItems.get(currentMenuItemIndex).getAction()).getScreen();
            uiManager.updateScreen(lastScreen);
}
        return lastScreen;
    }

    @Override
    public void setReturnScreen(Screen previousScreen) {
        this.previousScreen = previousScreen;
    }

    /** Desarma um "Reiniciar" pendente; navegar para outro item sempre cancela. */
    private void cancelPendingRestart() {
        for (MenuItem item : menuItems) {
            if (item.getAction() instanceof MenuAction.RestartHeadUnit) {
                ((MenuAction.RestartHeadUnit) item.getAction()).cancel();
            }
        }
    }

    public void processKey(Key key) {
        switch (key) {
            case UP: // Up
                cancelPendingRestart();
                currentMenuItemIndex--;
                if (currentMenuItemIndex < 0) {
                    currentMenuItemIndex = menuItems.size() - 1;
                }
                serviceManager.dispatchServiceManagerEvent(ServiceManagerEventType.MENU_ITEM_NAVIGATION, menuItems.get(currentMenuItemIndex).getId());
                serviceManager.getSharedPreferences().edit().putString(SharedPreferencesKeys.LAST_CLUSTER_MENU_ITEM.getKey(), menuItems.get(currentMenuItemIndex).getId()).apply();

                break;

            case DOWN: // Down
                cancelPendingRestart();
                currentMenuItemIndex++;
                currentMenuItemIndex = currentMenuItemIndex % menuItems.size();
                serviceManager.dispatchServiceManagerEvent(ServiceManagerEventType.MENU_ITEM_NAVIGATION, menuItems.get(currentMenuItemIndex).getId());
                serviceManager.getSharedPreferences().edit().putString(SharedPreferencesKeys.LAST_CLUSTER_MENU_ITEM.getKey(), menuItems.get(currentMenuItemIndex).getId()).apply();
                break;

            case ENTER: // Enter
                MenuAction action = menuItems.get(currentMenuItemIndex).getAction();
                if (menuItems.get(currentMenuItemIndex).getAction() instanceof MenuAction.NavigateTo) {
                    MainUiManager.getInstance().updateScreen(((MenuAction.NavigateTo) action).getScreen());
                } else if (action instanceof MenuAction.CycleValues) {
                    serviceManager.updateData(((MenuAction.CycleValues) action).carOptionID.getValue(), ((MenuAction.CycleValues) action).cycleNext());
                } else if (action instanceof MenuAction.ToggleDryingMode) {
                    ((MenuAction.ToggleDryingMode) action).toggle();
                } else if (action instanceof MenuAction.CycleFont) {
                    ((MenuAction.CycleFont) action).cycleNext();
                } else if (action instanceof MenuAction.ToggleCycleMode) {
                    ((MenuAction.ToggleCycleMode) action).toggle();
                } else if (action instanceof MenuAction.RestartHeadUnit) {
                    ((MenuAction.RestartHeadUnit) action).trigger();
                }
                break;
        }
    }

    // Interface base para as ações do menu
    private interface MenuAction {
        class NavigateTo implements MenuAction {
            private final Screen screen;
            public NavigateTo(Screen screen) { this.screen = screen; }
            public Screen getScreen() { return screen; }
        }

        class CycleValues implements MenuAction {
            private final List<Object> values;
            private int currentOptionIndex;
            private final CarConstants carOptionID;

            public CycleValues(List<Object> values, CarConstants carOptionID) {
                this.values = values;
                String fromCar = ServiceManager.getInstance().getData(carOptionID.getValue());
                this.currentOptionIndex = this.values.indexOf(Integer.parseInt(fromCar));
                if (this.currentOptionIndex == -1) this.currentOptionIndex = 0;
                this.carOptionID = carOptionID;
            }

            public String cycleNext() {
                if (!values.isEmpty()) {
                    this.currentOptionIndex = (this.currentOptionIndex + 1) % values.size();
                }
                return getCurrentValue();
            }

            public String getCurrentValue() {
                if (!values.isEmpty()) {
                    Object currentValue = values.get(currentOptionIndex);
                    if (currentValue instanceof Integer) {
                        return currentValue.toString();
                    }
                }
                return "";
            }

            public CarConstants getCarOptionID() {
                return carOptionID;
            }
        }

        class ToggleDryingMode implements MenuAction {
            public void toggle() {
                ServiceManager serviceManager = ServiceManager.getInstance();
                if (serviceManager.isDryingModeActive()) {
                    serviceManager.cancelDryingMode();
                } else {
                    serviceManager.startDryingMode();
                }
            }
        }

        /**
         * Reinicia a central sem tocar na tela. Como o ENTER também navega pelas
         * opções, o primeiro ENTER arma o item ("Confirmar?") e um segundo ENTER
         * em até 5 s dispara o reboot — evita reiniciar o carro por engano.
         * Mudar de item (UP/DOWN) desarma.
         */
        class RestartHeadUnit implements MenuAction {
            private static final long CONFIRM_WINDOW_MS = 5000;
            private final Handler handler = new Handler(Looper.getMainLooper());
            // processKey pode vir da thread do binder do input service.
            private volatile boolean armed;
            private volatile boolean triggered;
            private final Runnable disarm = new Runnable() {
                @Override
                public void run() {
                    if (armed) {
                        armed = false;
                        setStatus("");
                    }
                }
            };

            public void trigger() {
                if (triggered) return;
                if (!armed) {
                    armed = true;
                    setStatus("confirm");
                    handler.removeCallbacks(disarm);
                    handler.postDelayed(disarm, CONFIRM_WINDOW_MS);
                    return;
                }
                armed = false;
                triggered = true;
                handler.removeCallbacks(disarm);
                setStatus("sending");
                Thread thread = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        String error = HeadUnitRestarter.INSTANCE.restart();
                        if (error != null) {
                            // Volta a poder tentar; a central segue ligada.
                            handler.post(new Runnable() {
                                @Override
                                public void run() {
                                    triggered = false;
                                    setStatus("error");
                                }
                            });
                        }
                    }
                }, "cluster-restart");
                thread.start();
            }

            public void cancel() {
                if (armed) {
                    armed = false;
                    handler.removeCallbacks(disarm);
                    setStatus("");
                }
            }

            private void setStatus(String status) {
                ServiceManager.getInstance().dispatchServiceManagerEvent(
                        ServiceManagerEventType.RESTART_STATUS_CHANGED, status);
            }
        }

        class ToggleCycleMode implements MenuAction {
            public void toggle() {
                ServiceManager serviceManager = ServiceManager.getInstance();
                String current = serviceManager.getUpdatedData(CarConstants.CAR_HVAC_CYCLE_MODE.getValue());
                if (current != null) {
                    boolean cycleMode = current.equals("1");
                    serviceManager.updateData(CarConstants.CAR_HVAC_CYCLE_MODE.getValue(), cycleMode ? "0" : "1");
                    serviceManager.cancelMaxAcMode();
                    serviceManager.cancelDryingMode();
                }
            }
        }

        class CycleFont implements MenuAction {
            // Must match the font names the cluster widget embeds (fonts.css)
            private static final String[] FONTS = {"Khand", "Inter", "IBM Plex Sans", "Barlow Semi Condensed"};
            private int currentIndex;

            public CycleFont() {
                ServiceManager serviceManager = ServiceManager.getInstance();
                String current = serviceManager.getSharedPreferences()
                        .getString(SharedPreferencesKeys.LAST_CLUSTER_FONT.getKey(), "Khand");
                this.currentIndex = Arrays.asList(FONTS).indexOf(current);
                if (this.currentIndex == -1) this.currentIndex = 0;
            }

            public void cycleNext() {
                this.currentIndex = (this.currentIndex + 1) % FONTS.length;
                String font = FONTS[this.currentIndex];
                ServiceManager serviceManager = ServiceManager.getInstance();
                serviceManager.getSharedPreferences().edit()
                        .putString(SharedPreferencesKeys.LAST_CLUSTER_FONT.getKey(), font).apply();
                serviceManager.dispatchServiceManagerEvent(ServiceManagerEventType.FONT_CHANGED, font);
            }
        }
    }

    private static class MenuItem {
        public static final String MENU_ID_ESP = "option_1";
        public static final String MENU_ID_EVMODE = "option_2";
        public static final String MENU_ID_DRIVING_MODE = "option_3";
        public static final String MENU_ID_AC_CONTROL = "option_4";
        public static final String MENU_ID_MEDIA = "option_12";
        public static final String MENU_ID_STEER_MODE = "option_5";
        public static final String MENU_ID_REGENERATION_MODE = "option_6";
        public static final String MENU_ID_STATS = "option_7";
        public static final String MENU_ID_DRYING = "option_8";
        public static final String MENU_ID_FONT = "option_9";
        public static final String MENU_ID_CIRCULATION = "option_10";
        public static final String MENU_ID_RESTART = "option_11";
        private final String id;
        private final MenuAction action;

        public MenuItem(String id, MenuAction action) {
            this.id = id;
            this.action = action;
        }

        public String getId() { return id; }
        public MenuAction getAction() { return action; }
    }
}