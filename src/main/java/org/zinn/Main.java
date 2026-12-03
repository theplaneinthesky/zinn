package org.zinn;

import org.zinn.core.MusicPlayerManager;
import org.zinn.ui.ZinnTerminalUI;
import javax.sound.sampled.LineUnavailableException;

public class Main {
    public static void main(String[] args) {
        try {
            MusicPlayerManager playerManager = new MusicPlayerManager();
            ZinnTerminalUI ui = new ZinnTerminalUI(playerManager);

            // Arrancamos la interfaz interactiva
            ui.start();

        } catch (LineUnavailableException e) {
            System.err.println("❌ Error fatal: No se pudo acceder a la salida de audio del sistema.");
            e.printStackTrace();
        } catch (Exception e) {
            System.err.println("❌ Error inesperado al iniciar Zinn.");
            e.printStackTrace();
        }
    }
}
