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

    public AudioOutput(AudioPlayer player) {
        this.player = player;
    }

    public void start() throws LineUnavailableException {
        // Debe ser EXACTAMENTE igual al formato que pusimos en el Manager
        // 44100Hz, 16bits, 2 canales, Signed, Big Endian (true)
        AudioFormat format = new AudioFormat(44100f, 16, 2, true, true);

        DataLine.Info info = new DataLine.Info(SourceDataLine.class, format);
        SourceDataLine line = (SourceDataLine) AudioSystem.getLine(info);

        // Buffer de hardware más grande para evitar el sonido entrecortado
        line.open(format, 17640); // 100ms de buffer
        line.start();

        outputThread = new Thread(() -> {
            try {
                while (!Thread.currentThread().isInterrupted()) {
                    AudioFrame frame = player.provide();

                    if (frame != null) {
                        byte[] data = frame.getData();
                        // Solo escribimos si el frame está completo (múltiplo de 4)
                        int safeLength = (data.length / 4) * 4;
                        if (safeLength > 0) {
                            line.write(data, 0, safeLength);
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
                line.close();
            }
        });

        outputThread.setDaemon(true);
        outputThread.start();
    }
}