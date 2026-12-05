package com.winlator.kenshi;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.winlator.R;
import com.winlator.XServerDisplayActivity;
import com.winlator.container.Container;
import com.winlator.container.ContainerManager;
import com.winlator.core.AppUtils;
import com.winlator.core.DownloadProgressDialog;
import com.winlator.core.Callback;
import com.winlator.core.LocaleHelper;
import com.winlator.core.PreloaderDialog;
import com.winlator.xenvironment.RootFSInstaller;

import java.io.File;
import java.util.concurrent.Executors;

/** The only screen of the app: pick the Kenshi folder, tweak settings, play. */
public class KenshiActivity extends AppCompatActivity {
    private static final int REQUEST_PERMISSIONS = 1;
    private static final int REQUEST_PICK_FOLDER = 2;

    private KenshiSettings settings;
    private PreloaderDialog preloaderDialog;
    private boolean systemReady = false;

    private TextView tvDir, tvStatus, tvBigCores;
    private Spinner sResolution, sRenderer, sDXVK, sFps, sHud, sBox64, sAudio;
    private Switch swForceFullscreen, swPatchCfg, swBigCores, swDynaCache, swShowOverlay, swDebugLog, swCopyData, swKeepInBackground, swRunInBackground, swMuteInBackground, swAutoPip;
    private SeekBar sbOpacity, sbScale, sbCameraSensitivity;
    private Switch swInvertCameraY;
    private EditText etExtraEnv;

    private static final String[] RENDERER_LABELS = {
        "Auto (Vortek su Mali, Turnip su Adreno)",
        "DXVK + Vortek (Vulkan – consigliato Pixel/Mali)",
        "WineD3D + Gladio (OpenGL)",
        "WineD3D + Zink (OpenGL su Vulkan)",
        "DXVK + Turnip (solo GPU Adreno)"
    };
    private static final String[] DXVK_LABELS = {"Auto", "2.4.1", "1.10.3 (più compatibile)"};
    private static final String[] FPS_LABELS = {"30 (consigliato: meno calore e lag stabile)", "Nessun limite", "20", "25", "40", "60"};
    private static final String[] HUD_LABELS = {"Nessuno", "FPS", "Completo (FPS + GPU)"};
    private static final String[] BOX64_LABELS = {"Performance (consigliato)", "Turbo (sperimentale, può crashare)", "Intermedio", "Conservativo", "Stabilità (se crasha)"};
    private static final String[] AUDIO_LABELS = {"ALSA (bassa latenza)", "PulseAudio"};

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.kenshi_activity);
        getWindow().setStatusBarColor(getColor(R.color.kenshi_bg));
        if (getSupportActionBar() != null) getSupportActionBar().hide();

        if (com.winlator.services.ForegroundService.isSessionActive()) {
            // a game is running in the background: go back to it instead of starting another one
            startActivity(new Intent(this, XServerDisplayActivity.class).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
            finish();
            return;
        }
        settings = new KenshiSettings(this);
        preloaderDialog = new PreloaderDialog(this);
        bindViews();
        loadSettingsIntoViews();
        updateFolderStatus();

        if (!requestPermissionsIfNeeded()) {
            requestNotificationPermissionOnce();
            prepareSystem();
            exportLogsAsync();
        }
    }

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(LocaleHelper.setSystemLocale(newBase));
    }

    @Override
    protected void onPause() {
        if (settings != null) saveSettingsFromViews();
        super.onPause();
    }

    // ---- setup -----------------------------------------------------------------------------

    /** Android 13+: the background notification needs permission (asked once). */
    private void requestNotificationPermissionOnce() {
        if (android.os.Build.VERSION.SDK_INT < 33) return;
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return;
        android.content.SharedPreferences p = getSharedPreferences("kenshi_launcher_state", MODE_PRIVATE);
        if (p.getBoolean("notification_permission_asked", false)) return;
        p.edit().putBoolean("notification_permission_asked", true).apply();
        ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST_PERMISSIONS + 1);
    }

    private boolean requestPermissionsIfNeeded() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) return false;
        ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE, Manifest.permission.READ_EXTERNAL_STORAGE}, REQUEST_PERMISSIONS);
        return true;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_PERMISSIONS) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                prepareSystem();
            }
            else {
                new AlertDialog.Builder(this)
                    .setTitle("Permesso necessario")
                    .setMessage("Serve l'accesso alla memoria per leggere la cartella di Kenshi e scrivere i salvataggi.")
                    .setPositiveButton("Riprova", (d, w) -> requestPermissionsIfNeeded())
                    .setNegativeButton("Esci", (d, w) -> finish())
                    .show();
            }
        }
    }

    /** Installs the Wine/Box64 root file system (first launch) and the Kenshi container. */
    private void prepareSystem() {
        if (RootFSInstaller.isInstallNeeded(this)) {
            RootFSInstaller.install(this, this::ensureContainer);
        }
        else ensureContainer();
    }

    /** After a game session, copy the logs written by Kenshi/Wine where the user can read them. */
    private void exportLogsAsync() {
        Executors.newSingleThreadExecutor().execute(() -> {
            int n = KenshiMirror.exportGameFiles(this);
            if (n > 0 || settings.isDebugLog()) {
                runOnUiThread(() -> AppUtils.showToast(this, "Log salvati in Documenti/Kenshi"));
            }
        });
    }

    private void ensureContainer() {
        ensureContainer(null);
    }

    private void ensureContainer(Callback<Container> then) {
        ContainerManager manager = new ContainerManager(this);
        Container container = KenshiSetup.findContainer(manager, settings);
        if (container != null) {
            systemReady = true;
            if (then != null) then.call(container);
            return;
        }
        preloaderDialog.show(R.string.creating_container);
        KenshiSetup.createContainer(this, manager, settings, (created) -> {
            preloaderDialog.close();
            if (created == null) {
                AppUtils.showToast(this, "Impossibile creare il prefisso Wine");
                return;
            }
            systemReady = true;
            if (then != null) then.call(created);
        });
    }

    // ---- views -----------------------------------------------------------------------------

    private Spinner spinner(int id, String[] labels) {
        Spinner s = findViewById(id);
        s.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, labels));
        return s;
    }

    // ---- tabs ------------------------------------------------------------------------------

    private static final int[] TAB_IDS = {R.id.TabGame, R.id.TabGraphics, R.id.TabPerformance, R.id.TabTouch, R.id.TabMaintenance};
    private static final int[] PANEL_IDS = {R.id.PanelGame, R.id.PanelGraphics, R.id.PanelPerformance, R.id.PanelTouch, R.id.PanelMaintenance};

    private void setupTabs() {
        for (int i = 0; i < TAB_IDS.length; i++) {
            final int index = i;
            findViewById(TAB_IDS[i]).setOnClickListener(v -> selectTab(index));
        }
        selectTab(getSharedPreferences("kenshi_launcher_state", MODE_PRIVATE).getInt("tab", 0));
    }

    private void selectTab(int index) {
        if (index < 0 || index >= TAB_IDS.length) index = 0;
        int accent = ContextCompat.getColor(this, R.color.kenshi_accent);
        int dim = ContextCompat.getColor(this, R.color.kenshi_text_dim);
        int card = ContextCompat.getColor(this, R.color.kenshi_card);
        for (int i = 0; i < TAB_IDS.length; i++) {
            boolean selected = i == index;
            android.widget.TextView tab = findViewById(TAB_IDS[i]);
            tab.setTextColor(selected ? accent : dim);
            tab.setBackgroundColor(selected ? card : android.graphics.Color.TRANSPARENT);
            findViewById(PANEL_IDS[i]).setVisibility(selected ? View.VISIBLE : View.GONE);
        }
        getSharedPreferences("kenshi_launcher_state", MODE_PRIVATE).edit().putInt("tab", index).apply();
    }

    private void bindViews() {
        setupTabs();
        tvDir = findViewById(R.id.TVKenshiDir);
        tvStatus = findViewById(R.id.TVKenshiStatus);
        tvBigCores = findViewById(R.id.TVBigCores);
        sResolution = spinner(R.id.SResolution, KenshiSettings.RESOLUTIONS);
        sRenderer = spinner(R.id.SRenderer, RENDERER_LABELS);
        sDXVK = spinner(R.id.SDXVKVersion, DXVK_LABELS);
        sFps = spinner(R.id.SFpsLimit, FPS_LABELS);
        sHud = spinner(R.id.SHudMode, HUD_LABELS);
        sBox64 = spinner(R.id.SBox64Preset, BOX64_LABELS);
        sAudio = spinner(R.id.SAudio, AUDIO_LABELS);
        swForceFullscreen = findViewById(R.id.SWForceFullscreen);
        swPatchCfg = findViewById(R.id.SWPatchCfg);
        swBigCores = findViewById(R.id.SWBigCores);
        swDynaCache = findViewById(R.id.SWDynaCache);
        swShowOverlay = findViewById(R.id.SWShowOverlay);
        swKeepInBackground = findViewById(R.id.SWKeepInBackground);
        swRunInBackground = findViewById(R.id.SWRunInBackground);
        swMuteInBackground = findViewById(R.id.SWMuteInBackground);
        swAutoPip = findViewById(R.id.SWAutoPip);
        swKeepInBackground.setOnCheckedChangeListener((b, checked) -> {
            swRunInBackground.setEnabled(checked);
            swMuteInBackground.setEnabled(checked && swRunInBackground.isChecked());
        });
        swRunInBackground.setOnCheckedChangeListener((b, checked) -> swMuteInBackground.setEnabled(checked && swKeepInBackground.isChecked()));
        swDebugLog = findViewById(R.id.SWDebugLog);
        swCopyData = findViewById(R.id.SWCopyData);
        sbOpacity = findViewById(R.id.SBOpacity);
        sbScale = findViewById(R.id.SBScale);
        sbCameraSensitivity = findViewById(R.id.SBCameraSensitivity);
        swInvertCameraY = findViewById(R.id.SWInvertCameraY);
        etExtraEnv = findViewById(R.id.ETExtraEnv);

        tvBigCores.setText("Core usati: " + KenshiSetup.getBigCoresList() + "  (su Pixel 9: Cortex-X4 + 3× A720)");

        ((Button)findViewById(R.id.BTPickFolder)).setOnClickListener(v -> pickFolder());
        ((Button)findViewById(R.id.BTManualPath)).setOnClickListener(v -> enterPathManually());
        ((Button)findViewById(R.id.BTPlay)).setOnClickListener(v -> launch(false));
        ((Button)findViewById(R.id.BTOriginalLauncher)).setOnClickListener(v -> launch(true));
        ((Button)findViewById(R.id.BTRestoreCfg)).setOnClickListener(v -> {
            boolean ok = KenshiCfg.restoreBackup(KenshiMirror.getMirrorDir(this)) | KenshiCfg.restoreBackup(new File(settings.getKenshiDir()));
            AppUtils.showToast(this, ok ? "kenshi.cfg ripristinato" : "Nessun backup trovato");
        });
        ((Button)findViewById(R.id.BTRecopyData)).setOnClickListener(v -> {
            KenshiMirror.invalidateDataCopy(this);
            AppUtils.showToast(this, "Al prossimo GIOCA i dati copiati verranno riallineati alla cartella di Kenshi");
        });
        ((Button)findViewById(R.id.BTResetPrefix)).setOnClickListener(v -> resetPrefix());
        ((Button)findViewById(R.id.BTReinstall)).setOnClickListener(v -> new AlertDialog.Builder(this)
            .setMessage("Reinstallare Wine/Box64? Il prefisso di Kenshi verrà mantenuto.")
            .setPositiveButton("Reinstalla", (d, w) -> RootFSInstaller.install(this, this::ensureContainer))
            .setNegativeButton(android.R.string.cancel, null)
            .show());
    }

    private static int indexOf(String[] values, String value) {
        for (int i = 0; i < values.length; i++) if (values[i].equals(value)) return i;
        return 0;
    }

    private void loadSettingsIntoViews() {
        sResolution.setSelection(indexOf(KenshiSettings.RESOLUTIONS, settings.getResolution()));
        sRenderer.setSelection(indexOf(KenshiSettings.RENDERERS, settings.getRenderer()));
        sDXVK.setSelection(indexOf(KenshiSettings.DXVK_VERSIONS, settings.getDXVKVersion()));
        sFps.setSelection(indexOf(KenshiSettings.FPS_LIMITS, settings.getFpsLimit()));
        sHud.setSelection(indexOf(KenshiSettings.HUD_MODES, settings.getHudMode()));
        sBox64.setSelection(indexOf(KenshiSettings.BOX64_PRESETS, settings.getBox64Preset()));
        sAudio.setSelection(indexOf(KenshiSettings.AUDIO_DRIVERS, settings.getAudioDriver()));
        swForceFullscreen.setChecked(settings.isForceFullscreen());
        swPatchCfg.setChecked(settings.isPatchKenshiCfg());
        swBigCores.setChecked(settings.isBigCoresOnly());
        swDynaCache.setChecked(settings.isDynaCache());
        swShowOverlay.setChecked(settings.isShowOverlay());
        swKeepInBackground.setChecked(settings.isKeepInBackground());
        swRunInBackground.setChecked(settings.isRunInBackground());
        swRunInBackground.setEnabled(settings.isKeepInBackground());
        swMuteInBackground.setChecked(settings.isMuteInBackground());
        swAutoPip.setChecked(settings.isAutoPip());
        swMuteInBackground.setEnabled(settings.isKeepInBackground() && settings.isRunInBackground());
        swDebugLog.setChecked(settings.isDebugLog());
        swCopyData.setChecked(settings.isCopyData());
        sbOpacity.setProgress((int)(settings.getOverlayOpacity() * 100) - 10);
        sbScale.setProgress((int)((settings.getOverlayScale() - 0.6f) * 100));
        // 0.2 .. 4.0 in steps of 0.1
        sbCameraSensitivity.setProgress(Math.round(settings.getCameraSensitivity() * 10) - 2);
        swInvertCameraY.setChecked(settings.isInvertCameraY());
        etExtraEnv.setText(settings.getExtraEnvVars());
    }

    private void saveSettingsFromViews() {
        settings.setResolution(KenshiSettings.RESOLUTIONS[sResolution.getSelectedItemPosition()]);
        settings.setRenderer(KenshiSettings.RENDERERS[sRenderer.getSelectedItemPosition()]);
        settings.setDXVKVersion(KenshiSettings.DXVK_VERSIONS[sDXVK.getSelectedItemPosition()]);
        settings.setFpsLimit(KenshiSettings.FPS_LIMITS[sFps.getSelectedItemPosition()]);
        settings.setHudMode(KenshiSettings.HUD_MODES[sHud.getSelectedItemPosition()]);
        settings.setBox64Preset(KenshiSettings.BOX64_PRESETS[sBox64.getSelectedItemPosition()]);
        settings.setAudioDriver(KenshiSettings.AUDIO_DRIVERS[sAudio.getSelectedItemPosition()]);
        settings.setForceFullscreen(swForceFullscreen.isChecked());
        settings.setPatchKenshiCfg(swPatchCfg.isChecked());
        settings.setBigCoresOnly(swBigCores.isChecked());
        settings.setDynaCache(swDynaCache.isChecked());
        settings.setShowOverlay(swShowOverlay.isChecked());
        settings.setKeepInBackground(swKeepInBackground.isChecked());
        settings.setRunInBackground(swRunInBackground.isChecked());
        settings.setMuteInBackground(swMuteInBackground.isChecked());
        settings.setAutoPip(swAutoPip.isChecked());
        settings.setDebugLog(swDebugLog.isChecked());
        settings.setCopyData(swCopyData.isChecked());
        settings.setOverlayOpacity((sbOpacity.getProgress() + 10) / 100f);
        settings.setOverlayScale(0.6f + sbScale.getProgress() / 100f);
        settings.setCameraSensitivity((sbCameraSensitivity.getProgress() + 2) / 10f);
        settings.setInvertCameraY(swInvertCameraY.isChecked());
        settings.setExtraEnvVars(etExtraEnv.getText().toString());
    }

    private void updateFolderStatus() {
        String dir = settings.getKenshiDir();
        if (dir.isEmpty()) {
            tvDir.setText("Nessuna cartella selezionata");
            tvStatus.setText("Seleziona la cartella dove hai copiato Kenshi (quella che contiene kenshi_x64.exe).");
            tvStatus.setTextColor(getColor(R.color.kenshi_warn));
            return;
        }
        tvDir.setText(dir);
        File exe = KenshiSetup.findKenshiExe(dir);
        if (exe == null) {
            StringBuilder found = new StringBuilder();
            for (File f : KenshiSetup.listExes(dir)) found.append(found.length() > 0 ? ", " : "").append(f.getName());
            tvStatus.setText("✗ Eseguibile di Kenshi (kenshi_x64.exe / kenshi_GOG_x64.exe) non trovato" +
                (found.length() > 0 ? "\n.exe presenti: " + found : "\nNessun .exe in questa cartella: hai scelto la cartella giusta?"));
            tvStatus.setTextColor(getColor(R.color.kenshi_warn));
            return;
        }
        StringBuilder sb = new StringBuilder("✓ Kenshi trovato");
        sb.append(" (").append(exe.getName()).append(")");
        sb.append(KenshiCfg.find(new File(dir)) != null ? " · kenshi.cfg presente" : " · kenshi.cfg non ancora creato (verrà creato al primo avvio del gioco)");
        if (KenshiSetup.looksLikeSteamCopy(dir)) sb.append("\n⚠ Copia Steam: senza client Steam potrebbe non avviarsi. La versione GOG funziona senza DRM.");
        tvStatus.setText(sb.toString());
        tvStatus.setTextColor(getColor(R.color.kenshi_ok));
    }

    // ---- folder selection ------------------------------------------------------------------

    private void pickFolder() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        startActivityForResult(intent, REQUEST_PICK_FOLDER);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_PICK_FOLDER && resultCode == RESULT_OK && data != null) {
            Uri uri = data.getData();
            String path = KenshiSetup.treeUriToPath(uri);
            if (path == null) {
                AppUtils.showToast(this, "Cartella non supportata, usa \"Percorso manuale\"");
                return;
            }
            setKenshiDir(path);
        }
    }

    private void enterPathManually() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setText(settings.getKenshiDir().isEmpty() ? "/storage/emulated/0/Games/Kenshi" : settings.getKenshiDir());
        input.setTextColor(Color.WHITE);
        new AlertDialog.Builder(this)
            .setTitle("Percorso di Kenshi")
            .setView(input)
            .setPositiveButton(android.R.string.ok, (d, w) -> setKenshiDir(input.getText().toString().trim()))
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    private void setKenshiDir(String path) {
        while (path.endsWith("/") && path.length() > 1) path = path.substring(0, path.length() - 1);
        if (path.contains(":")) {
            AppUtils.showToast(this, "Il percorso non può contenere ':'");
            return;
        }
        settings.setKenshiDir(path);
        updateFolderStatus();
        if (KenshiSetup.findKenshiExe(path) == null) {
            AppUtils.showToast(this, "Eseguibile di Kenshi non trovato in " + path);
        }
    }

    // ---- launch ----------------------------------------------------------------------------

    private void launch(boolean originalLauncher) {
        saveSettingsFromViews();
        String dir = settings.getKenshiDir();
        if (originalLauncher) {
            chooseExeAndLaunch(dir);
            return;
        }
        File exe = KenshiSetup.findKenshiExe(dir);
        if (exe == null) {
            AppUtils.showToast(this, "Seleziona prima una cartella valida di Kenshi");
            return;
        }
        launchExe(exe, false);
    }

    /**
     * Kenshi may not ship a separate launcher .exe: its options dialog can be part of the game
     * executable. So let the user pick which .exe of the install folder to run.
     */
    private void chooseExeAndLaunch(String dir) {
        final java.util.ArrayList<File> exes = KenshiSetup.listExes(dir);
        if (exes.isEmpty()) {
            AppUtils.showToast(this, "Nessun file .exe nella cartella selezionata");
            return;
        }
        String[] names = new String[exes.size()];
        for (int i = 0; i < names.length; i++) names[i] = exes.get(i).getName();
        new AlertDialog.Builder(this)
            .setTitle("Quale eseguibile avviare?")
            .setItems(names, (d, which) -> launchExe(exes.get(which), true))
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    private void launchExe(File exe, boolean originalLauncher) {
        if (!systemReady) {
            AppUtils.showToast(this, "Installazione dei file di sistema in corso…");
            prepareSystem();
            return;
        }
        ensureContainer((container) -> {
            // Android does not allow executing code from shared storage: mirror the game
            // binaries into private storage (data files are only linked, not copied).
            final File srcDir = new File(settings.getKenshiDir());
            final String relativeExe = srcDir.toURI().relativize(exe.toURI()).getPath();
            final DownloadProgressDialog dialog = new DownloadProgressDialog(this);
            dialog.show(R.string.loading);
            dialog.setText("Preparazione dei file di gioco…");
            dialog.setProgressText("");
            Executors.newSingleThreadExecutor().execute(() -> {
                File gameDir = KenshiMirror.sync(this, srcDir, new KenshiMirror.ProgressListener() {
                    @Override
                    public void onProgress(String fileName, int copied) {
                        runOnUiThread(() -> {
                            dialog.setText("Copia " + fileName);
                            dialog.setProgressText(String.valueOf(copied + 1));
                        });
                    }

                    @Override
                    public void onDataProgress(long copiedBytes, long totalBytes) {
                        runOnUiThread(() -> {
                            dialog.setText("Copia dei dati di gioco in memoria interna (solo la prima volta)…");
                            dialog.setProgress(totalBytes > 0 ? (int)(copiedBytes * 100 / totalBytes) : 0);
                            dialog.setProgressText(String.format(java.util.Locale.ITALIAN, "%.2f / %.2f GB", copiedBytes / 1e9, totalBytes / 1e9));
                        });
                    }

                    @Override
                    public boolean confirmDataCopy(long totalBytes, long freeBytes) {
                        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
                        final boolean[] answer = {false};
                        runOnUiThread(() -> new AlertDialog.Builder(KenshiActivity.this)
                            .setTitle("Caricamenti più veloci")
                            .setMessage(String.format(java.util.Locale.ITALIAN,
                                "Dalla memoria condivisa Kenshi carica molto lentamente (Android filtra ogni accesso ai file).\n\n" +
                                "Copio la cartella \"data\" del gioco (%.1f GB) nella memoria interna dell'app? Spazio libero: %.1f GB. " +
                                "La copia si fa una volta sola; i salvataggi restano nella tua cartella.",
                                totalBytes / 1e9, freeBytes / 1e9))
                            .setPositiveButton("Copia", (d, w) -> answer[0] = true)
                            .setNegativeButton("No, lascia collegati", (d, w) -> {
                                settings.setCopyData(false);
                                swCopyData.setChecked(false);
                            })
                            .setOnDismissListener(d -> latch.countDown())
                            .show());
                        try {
                            latch.await();
                        }
                        catch (InterruptedException e) {}
                        return answer[0];
                    }
                }, settings.isCopyData());
                runOnUiThread(() -> {
                    dialog.close();
                    if (KenshiMirror.lastDataMessage != null) AppUtils.showToast(this, KenshiMirror.lastDataMessage);
                    if (gameDir == null) {
                        AppUtils.showToast(this, "Impossibile preparare i file di gioco (spazio libero?)");
                        return;
                    }
                    KenshiSetup.applySettings(this, container, settings, gameDir);

                    Intent intent = new Intent(this, XServerDisplayActivity.class);
                    intent.putExtra("container_id", container.id);
                    intent.putExtra("exec_path", new File(gameDir, relativeExe).getPath());
                    intent.putExtra("kenshi_mode", true);
                    intent.putExtra("kenshi_original_launcher", originalLauncher);
                    startActivity(intent);
                    finish();
                });
            });
        });
    }

    private void resetPrefix() {
        new AlertDialog.Builder(this)
            .setTitle("Ricrea prefisso Wine")
            .setMessage("Elimina e ricrea il prefisso Wine di Kenshi. La cartella di Kenshi (gioco e salvataggi) non viene toccata.")
            .setPositiveButton("Ricrea", (d, w) -> {
                ContainerManager manager = new ContainerManager(this);
                Container container = KenshiSetup.findContainer(manager, settings);
                systemReady = false;
                if (container == null) {
                    ensureContainer();
                    return;
                }
                preloaderDialog.show(R.string.removing_container);
                manager.removeContainerAsync(container, () -> {
                    preloaderDialog.close();
                    settings.setContainerId(0);
                    ensureContainer();
                });
            })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }
}
