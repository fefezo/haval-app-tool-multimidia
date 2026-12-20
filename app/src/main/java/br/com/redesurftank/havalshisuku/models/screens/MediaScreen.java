package br.com.redesurftank.havalshisuku.models.screens;

import java.util.Arrays;

import br.com.redesurftank.havalshisuku.managers.CarMediaManager;
import br.com.redesurftank.havalshisuku.managers.ServiceManager;
import br.com.redesurftank.havalshisuku.models.MainUiManager;
import br.com.redesurftank.havalshisuku.models.ServiceManagerEventType;

/**
 * Tela "Mídia" do cluster (protótipo 2 · Console): capa à esquerda, metadados à
 * direita e barra de transporte segmentada.
 *
 * O volante tem só UP/DOWN/ENTER/BACK, então UP/DOWN move o foco entre os três
 * botões (Anterior · Play/Pausa · Próxima) e ENTER aciona o foco. Os dados vêm
 * do [CarMediaManager] e mudam por conta própria — a tela só escolhe o foco.
 */
public class MediaScreen implements Screen {

    public static final String FOCUS_PREVIOUS = "previous";
    public static final String FOCUS_PLAY_PAUSE = "playpause";
    public static final String FOCUS_NEXT = "next";

    // Ordem em que UP/DOWN percorre os botões (mesma ordem visual da barra).
    private static final String[] FOCUS_ORDER = {
            FOCUS_PREVIOUS, FOCUS_PLAY_PAUSE, FOCUS_NEXT
    };

    private String focus = FOCUS_PLAY_PAUSE;
    private ServiceManager serviceManager;
    private Screen previousScreen = this;

    @Override
    public String getJsName() {
        return "media";
    }

    @Override
    public void processKey(Key key) {
        switch (key) {
            case UP:
                moveFocus(-1);
                break;
            case DOWN:
                moveFocus(1);
                break;
            case ENTER:
                switch (focus) {
                    case FOCUS_PREVIOUS:
                        CarMediaManager.INSTANCE.previous();
                        break;
                    case FOCUS_NEXT:
                        CarMediaManager.INSTANCE.next();
                        break;
                    default:
                        CarMediaManager.INSTANCE.togglePlayPause();
                        break;
                }
                break;
            case BACK:
            case BACK_LONG:
                MainUiManager.getInstance().updateScreen(previousScreen);
                break;
        }
    }

    private void moveFocus(int delta) {
        int index = Arrays.asList(FOCUS_ORDER).indexOf(focus);
        index = (index + delta + FOCUS_ORDER.length) % FOCUS_ORDER.length;
        focus = FOCUS_ORDER[index];
        dispatchFocus();
    }

    private void dispatchFocus() {
        serviceManager.dispatchServiceManagerEvent(
                ServiceManagerEventType.MEDIA_FOCUS_CHANGED, focus);
    }

    @Override
    public void initialize() {
        this.serviceManager = ServiceManager.getInstance();
        serviceManager.dispatchServiceManagerEvent(ServiceManagerEventType.UPDATE_SCREEN, this);
        dispatchFocus();
        // Ao abrir a tela, tenta de novo: acesso a notificações pode ter sido
        // concedido tarde, ou o listener pode ter caído desde o boot.
        CarMediaManager.INSTANCE.refresh();
        // Reenvia o snapshot com capa: o widget pode ter sido recriado e o estado
        // do JS ter sido perdido (WebView recriado / troca de tela).
        CarMediaManager.INSTANCE.publish(true, true);
    }

    @Override
    public void setReturnScreen(Screen previousScreen) {
        this.previousScreen = previousScreen;
    }
}
