package com.lanmedia.server;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.PowerManager;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;

import java.io.File;
import java.util.List;

public final class MainActivity extends AppCompatActivity implements ServerState.Listener {

    private ServerConfig config;

    private TextView statusBadge;
    private TextView urlsText;
    private TextView alertsText;
    private MaterialButton toggleButton;
    private TextInputEditText serverNameInput;
    private TextInputEditText portInput;
    private LinearLayout foldersContainer;
    private TextView emptyFoldersText;
    private MaterialButton storagePermButton;
    private MaterialButton batteryPermButton;

    private final ActivityResultLauncher<String> permissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> updatePermissionButtons());

    private final ActivityResultLauncher<Intent> folderPickerLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                    Uri treeUri = result.getData().getData();
                    String resolved = resolveTreeUriToPath(treeUri);
                    if (resolved != null) {
                        config.addFolder(resolved);
                        renderFolders();
                    } else {
                        Toast.makeText(this, R.string.msg_tree_uri_fallback, Toast.LENGTH_LONG).show();
                        showManualPathDialog();
                    }
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        config = new ServerConfig(this);

        statusBadge = findViewById(R.id.statusBadge);
        urlsText = findViewById(R.id.urlsText);
        alertsText = findViewById(R.id.alertsText);
        toggleButton = findViewById(R.id.toggleServerButton);
        serverNameInput = findViewById(R.id.serverNameInput);
        portInput = findViewById(R.id.portInput);
        foldersContainer = findViewById(R.id.foldersContainer);
        emptyFoldersText = findViewById(R.id.emptyFoldersText);
        storagePermButton = findViewById(R.id.storagePermButton);
        batteryPermButton = findViewById(R.id.batteryPermButton);

        serverNameInput.setText(config.getServerName());
        portInput.setText(String.valueOf(config.getFtpPort()));

        toggleButton.setOnClickListener(v -> onToggleServer());
        findViewById(R.id.pickFolderButton).setOnClickListener(v -> launchFolderPicker());
        findViewById(R.id.manualPathButton).setOnClickListener(v -> showManualPathDialog());
        storagePermButton.setOnClickListener(v -> requestStoragePermission());
        batteryPermButton.setOnClickListener(v -> requestBatteryExemption());

        renderFolders();
    }

    @Override
    protected void onStart() {
        super.onStart();
        ServerState.addListener(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        renderState(ServerState.getLastState());
        updatePermissionButtons();
        renderFolders();
    }

    @Override
    protected void onStop() {
        ServerState.removeListener(this);
        super.onStop();
    }

    @Override
    public void onStateChanged(ServerState.Snapshot state) {
        runOnUiThread(() -> renderState(state));
    }

    private void onToggleServer() {
        ServerState.Status status = ServerState.getLastState().status;
        if (status == ServerState.Status.RUNNING || status == ServerState.Status.STARTING) {
            Intent stopIntent = new Intent(this, MediaServerService.class)
                    .setAction(MediaServerService.ACTION_STOP);
            startService(stopIntent);
            return;
        }

        if (!persistInputs()) {
            return;
        }
        requestNotificationsIfNeeded();

        Intent startIntent = new Intent(this, MediaServerService.class)
                .setAction(MediaServerService.ACTION_START);
        ContextCompat.startForegroundService(this, startIntent);
    }

    private boolean persistInputs() {
        String name = serverNameInput.getText() != null ? serverNameInput.getText().toString().trim() : "";
        String portStr = portInput.getText() != null ? portInput.getText().toString().trim() : "";

        int port;
        try {
            port = Integer.parseInt(portStr);
        } catch (NumberFormatException e) {
            portInput.setError(getString(R.string.err_invalid_port));
            return false;
        }
        if (port < 1024 || port > 65535) {
            portInput.setError(getString(R.string.err_invalid_port));
            return false;
        }

        portInput.setError(null);
        config.setServerName(name.isEmpty() ? ServerConfig.DEFAULT_SERVER_NAME : name);
        config.setFtpPort(port);
        return true;
    }

    private void renderState(ServerState.Snapshot state) {
        boolean isRunning = state.status == ServerState.Status.RUNNING;
        boolean isStarting = state.status == ServerState.Status.STARTING;

        switch (state.status) {
            case RUNNING:
                statusBadge.setText(R.string.status_running);
                toggleButton.setText(R.string.action_stop_server);
                break;
            case STARTING:
                statusBadge.setText(R.string.status_starting);
                toggleButton.setText(R.string.action_stop_server);
                break;
            case ERROR:
                statusBadge.setText(R.string.status_error);
                toggleButton.setText(R.string.action_start_server);
                break;
            case STOPPED:
            default:
                statusBadge.setText(R.string.status_stopped);
                toggleButton.setText(R.string.action_start_server);
                break;
        }

        serverNameInput.setEnabled(!isRunning && !isStarting);
        portInput.setEnabled(!isRunning && !isStarting);

        if (isRunning) {
            if (state.addresses.isEmpty()) {
                urlsText.setText(getString(R.string.msg_no_lan_ip, state.port));
            } else {
                StringBuilder sb = new StringBuilder();
                for (String ip : state.addresses) {
                    if (sb.length() > 0) {
                        sb.append('\n');
                    }
                    sb.append("ftp://").append(ip).append(':').append(state.port);
                }
                sb.append("\nmDNS: ").append(state.serverName).append(" (_ftp._tcp)");
                urlsText.setText(sb.toString());
            }
        } else {
            urlsText.setText(R.string.msg_server_idle);
        }

        StringBuilder alerts = new StringBuilder();
        if (state.errorMessage != null && !state.errorMessage.isEmpty()) {
            alerts.append("Error: ").append(state.errorMessage);
        }
        for (String warning : state.warnings) {
            if (alerts.length() > 0) {
                alerts.append('\n');
            }
            alerts.append("Warning: ").append(warning);
        }

        if (alerts.length() > 0) {
            alertsText.setText(alerts.toString());
            alertsText.setVisibility(View.VISIBLE);
        } else {
            alertsText.setVisibility(View.GONE);
        }
    }

    private void renderFolders() {
        foldersContainer.removeAllViews();
        List<String> folders = config.getSharedFolders();
        emptyFoldersText.setVisibility(folders.isEmpty() ? View.VISIBLE : View.GONE);

        for (String path : folders) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, 8, 0, 8);

            TextView pathTv = new TextView(this);
            LinearLayout.LayoutParams tvParams = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            );
            pathTv.setLayoutParams(tvParams);
            pathTv.setText(path);

            MaterialButton removeBtn = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
            removeBtn.setText(R.string.action_remove);
            removeBtn.setFocusable(true);
            removeBtn.setOnClickListener(v -> {
                config.removeFolder(path);
                renderFolders();
            });

            row.addView(pathTv);
            row.addView(removeBtn);
            foldersContainer.addView(row);
        }
    }

    private void launchFolderPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        if (intent.resolveActivity(getPackageManager()) != null) {
            folderPickerLauncher.launch(intent);
        } else {
            showManualPathDialog();
        }
    }

    private void showManualPathDialog() {
        EditText input = new EditText(this);
        input.setHint("/storage/emulated/0/Movies");
        input.setText(Environment.getExternalStorageDirectory().getAbsolutePath());
        new AlertDialog.Builder(this)
                .setTitle(R.string.action_add_path)
                .setView(input)
                .setPositiveButton(android.R.string.ok, (d, which) -> {
                    String path = input.getText().toString().trim();
                    if (!path.isEmpty()) {
                        config.addFolder(path);
                        renderFolders();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private String resolveTreeUriToPath(Uri treeUri) {
        if (treeUri == null) {
            return null;
        }
        try {
            String docId = DocumentsContract.getTreeDocumentId(treeUri);
            if (docId == null || !docId.contains(":")) {
                return null;
            }
            String[] parts = docId.split(":", 2);
            String volume = parts[0];
            String rel = parts.length > 1 ? parts[1] : "";
            File base = "primary".equalsIgnoreCase(volume)
                    ? Environment.getExternalStorageDirectory()
                    : new File("/storage", volume);
            File full = rel.isEmpty() ? base : new File(base, rel);
            return full.getAbsolutePath();
        } catch (Exception e) {
            return null;
        }
    }

    private void updatePermissionButtons() {
        boolean hasStorage = hasStoragePermission();
        storagePermButton.setText(hasStorage ? R.string.perm_storage_granted : R.string.perm_storage_grant);
        storagePermButton.setEnabled(!hasStorage);

        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean ignoringBattery = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        batteryPermButton.setText(ignoringBattery ? R.string.perm_battery_granted : R.string.perm_battery_grant);
        batteryPermButton.setEnabled(!ignoringBattery);
    }

    private boolean hasStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        return ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void requestStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            if (intent.resolveActivity(getPackageManager()) != null) {
                startActivity(intent);
            } else {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            }
        } else {
            permissionLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE);
        }
    }

    @SuppressLint("BatteryLife")
    private void requestBatteryExemption() {
        Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:" + getPackageName()));
        if (intent.resolveActivity(getPackageManager()) != null) {
            startActivity(intent);
        }
    }

    private void requestNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
        }
    }
}
