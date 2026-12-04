package org.zinn.core;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.track.playback.AudioFrame;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sound.sampled.*;

public class AudioOutput {

    private static final Logger log = LoggerFactory.getLogger(AudioOutput.class);

    private final AudioPlayer player;
    private Thread outputThread;
    private volatile SourceDataLine line;

    public AudioOutput(AudioPlayer player) {
        this.player = player;
    }

    public void start() throws LineUnavailableException {
        // Debe ser EXACTAMENTE igual al formato que pusimos en el Manager
        // 44100Hz, 16bits, 2 canales, Signed, Big Endian (true)
        AudioFormat format = new AudioFormat(44100f, 16, 2, true, true);

        DataLine.Info info = new DataLine.Info(SourceDataLine.class, format);
        SourceDataLine openedLine = (SourceDataLine) AudioSystem.getLine(info);
        this.line = openedLine;

        // Buffer de hardware más grande para evitar el sonido entrecortado
        openedLine.open(format, 17640); // 100ms de buffer
        openedLine.start();

        outputThread = new Thread(() -> {
            try {
                while (!Thread.currentThread().isInterrupted()) {
                    AudioFrame frame = player.provide();

                    if (frame != null) {
                        byte[] data = frame.getData();
                        // Solo escribimos si el frame está completo (múltiplo de 4)
                        int safeLength = (data.length / 4) * 4;
                        if (safeLength > 0) {
                            openedLine.write(data, 0, safeLength);
                        }
                    } else {
                        // Si no hay audio, esperamos un poco
                        Thread.sleep(10);
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                log.error("Error en la salida de audio", e);
            } finally {
                openedLine.close();
            }
        });

        outputThread.setDaemon(true);
        outputThread.start();
    }

    /** Descarta de inmediato el audio pendiente en el buffer de hardware. */
    public void flush() {
        SourceDataLine current = this.line;
        if (current != null && current.isOpen()) {
            try {
                current.flush();
            } catch (RuntimeException e) {
                log.debug("No se pudo vaciar la línea de audio", e);
            }
        }
    }
}