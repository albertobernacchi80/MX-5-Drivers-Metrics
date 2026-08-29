package com.mx5.driversmetrics;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.car.app.CarContext;
import androidx.car.app.Screen;
import androidx.car.app.model.Action;
import androidx.car.app.model.Header;
import androidx.car.app.model.ItemList;
import androidx.car.app.model.ListTemplate;
import androidx.car.app.model.Row;
import androidx.car.app.model.Template;

import java.util.Locale;

/**
 * Schermata Telemetria: "Avvia registrazione" campiona velocità, G,
 * posizione GPS e gli altri indicatori una volta al secondo; "Arresta registrazione"
 * chiude la sessione e genera in background il report CSV + immagine del percorso,
 * inviati via email secondo i parametri configurati in Impostazioni email sul telefono.
 */
public final class RecordingScreen extends Screen implements androidx.lifecycle.DefaultLifecycleObserver {

    private final Handler handler = new Handler(Looper.getMainLooper());
    private TelemetryRecorder.Status lastStatus = null;
    private long lastElapsedSec = -1;
    // Aggiorna lo schermo ogni 2 secondi, e solo se stato o durata sono davvero cambiati
    // dall'ultima volta — non a un ritmo fisso incondizionato come prima (era ogni 500ms,
    // sempre, anche a riposo). Su un head unit reale (Mazda MX-5) si è verificato che
    // "Avvia registrazione" e la freccia Indietro a volte non rispondevano alla rotellina
    // (con il touch invece funzionavano sempre): ogni invalidate() sostituisce il template
    // con uno nuovo, e se capita mentre l'host sta ancora elaborando la selezione fatta con
    // la rotellina il click va perso — un tocco invece è un evento singolo immediato, meno
    // esposto a questa corsa critica. A riposo (nessuna registrazione in corso) qui non
    // cambia mai nulla, quindi ora non si invalida più affatto finché lo stato non cambia
    // davvero, eliminando il problema proprio nel momento in cui si preme "Avvia
    // registrazione"; durante la registrazione l'intervallo più largo (2s invece di 0,5s)
    // riduce di molto la stessa finestra di rischio per "Arresta registrazione" e Indietro.
    private static final long TICK_MS = 2000;
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            TelemetryRecorder rec = TelemetryRecorder.getInstance();
            TelemetryRecorder.Status status = rec.getStatus();
            long elapsedSec = rec.getElapsedMs() / 1000;
            if (status != lastStatus || elapsedSec != lastElapsedSec) {
                lastStatus = status;
                lastElapsedSec = elapsedSec;
                invalidate();
            }
            handler.postDelayed(this, TICK_MS);
        }
    };

    public RecordingScreen(@NonNull CarContext context) {
        super(context);
        getLifecycle().addObserver(this);
    }

    @NonNull
    @Override
    public Template onGetTemplate() {
        TelemetryRecorder rec = TelemetryRecorder.getInstance();
        TelemetryRecorder.Status status = rec.getStatus();

        ItemList.Builder list = new ItemList.Builder();

        Row.Builder toggle = new Row.Builder();
        switch (status) {
            case RECORDING:
                toggle.setTitle("■ Arresta registrazione")
                        .addText("La registrazione verrà chiusa e il report inviato via email")
                        .setOnClickListener(() -> {
                            rec.stopAndSend(getCarContext());
                            invalidate();
                        });
                break;
            case WAITING_GPS:
                toggle.setTitle("In attesa del GPS…")
                        .addText("La registrazione parte appena il telefono aggancia la posizione (max qualche secondo)");
                break;
            case PROCESSING:
                toggle.setTitle("Elaborazione in corso…")
                        .addText("Generazione CSV, mappa percorso e invio email");
                break;
            default:
                toggle.setTitle("▶ Avvia registrazione")
                        .addText("Campiona velocità, G e posizione GPS una volta al secondo")
                        .setOnClickListener(() -> {
                            rec.start();
                            invalidate();
                        });
                break;
        }
        list.addItem(toggle.build());

        list.addItem(new Row.Builder()
                .setTitle("Stato")
                .addText(statusLabel(status, rec.getStatusMessage()))
                .build());

        if (status == TelemetryRecorder.Status.RECORDING || status == TelemetryRecorder.Status.PROCESSING
                || rec.getSampleCount() > 0) {
            list.addItem(new Row.Builder()
                    .setTitle("Durata registrazione")
                    .addText(formatElapsed(rec.getElapsedMs()))
                    .build());
            list.addItem(new Row.Builder()
                    .setTitle("Campioni registrati")
                    .addText(String.valueOf(rec.getSampleCount()))
                    .build());
        }

        Header header = new Header.Builder()
                .setTitle("Telemetria")
                .setStartHeaderAction(Action.BACK)
                .build();

        return new ListTemplate.Builder()
                .setHeader(header)
                .setSingleList(list.build())
                .build();
    }

    private String statusLabel(TelemetryRecorder.Status status, String message) {
        switch (status) {
            case RECORDING: return "Registrazione in corso";
            case WAITING_GPS: return "In attesa del segnale GPS…";
            case PROCESSING: return "Generazione report e invio email…";
            case SENT: return message.isEmpty() ? "Report inviato" : message;
            case ERROR: return message.isEmpty() ? "Errore durante l'invio" : message;
            default: return "Pronta";
        }
    }

    private String formatElapsed(long elapsedMs) {
        long totalSec = Math.max(0, elapsedMs / 1000);
        long hh = totalSec / 3600, mm = (totalSec % 3600) / 60, ss = totalSec % 60;
        return hh > 0
                ? String.format(Locale.ROOT, "%d:%02d:%02d", hh, mm, ss)
                : String.format(Locale.ROOT, "%d:%02d", mm, ss);
    }

    @Override
    public void onStart(@NonNull androidx.lifecycle.LifecycleOwner owner) {
        SensorHub.ensureStarted(getCarContext());
        // Inizializza la "ultima situazione vista" allo stato reale corrente, non a un
        // valore-sentinella: altrimenti il primissimo giro di tick, pochi istanti dopo
        // l'apertura della schermata, trova sempre "qualcosa di cambiato" (anche se non è
        // cambiato nulla) e invalida comunque — proprio la finestra in cui un click di
        // rotellina fatto subito dopo l'ingresso nella schermata (su "Avvia registrazione"
        // o sulla freccia Indietro) rischia di andare perso. Da qui in poi si invalida solo
        // quando stato o durata sono davvero diversi da quando la schermata è comparsa.
        TelemetryRecorder rec = TelemetryRecorder.getInstance();
        lastStatus = rec.getStatus();
        lastElapsedSec = rec.getElapsedMs() / 1000;
        handler.post(tick);
    }

    @Override
    public void onStop(@NonNull androidx.lifecycle.LifecycleOwner owner) {
        handler.removeCallbacksAndMessages(null);
    }
}
