package com.lanmedia.server;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.widget.ImageViewCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.color.DynamicColors;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.util.List;

public final class MainActivity extends AppCompatActivity implements ServerState.Listener {

    private static final boolean IS_FULL_FLAVOR = BuildConfig.ENABLE_FTP && BuildConfig.ENABLE_DLNA;

    private ServerConfig config;

    private TextView appSubtitleText;
    private MaterialButton refreshButton;
    private MaterialButton settingsButton;
    private LinearLayout statusPill;
    private View statusDot;
    private TextView statusBadge;
    private TextView portBadge;
    private TextView mdnsLabel;
    private TextView clientsBadge;
    private LinearLayout protocolTogglesContainer;
    private MaterialSwitch ftpSwitch;
    private MaterialSwitch dlnaSwitch;
    private MaterialSwitch webdavSwitch;
    private TextView idleMessageText;
    private LinearLayout endpointsContainer;
    private LinearLayout alertsBanner;
    private ImageView alertsIcon;
    private TextView alertsText;
    private MaterialButton toggleButton;

    private MaterialCardView permissionsCard;
    private MaterialButton storagePermButton;
    private MaterialButton batteryPermButton;

    private TextView folderCountText;
    private MaterialCardView emptyFoldersCard;
    private LinearLayout foldersContainer;

    private boolean updatingSwitches = false;

    private final ActivityResultLauncher<String> permissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> updatePermissionCard());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        config = new ServerConfig(this);

        appSubtitleText = findViewById(R.id.appSubtitleText);
        refreshButton = findViewById(R.id.refreshButton);
        settingsButton = findViewById(R.id.settingsButton);
        statusPill = findViewById(R.id.statusPill);
        statusDot = findViewById(R.id.statusDot);
        statusBadge = findViewById(R.id.statusBadge);
        portBadge = findViewById(R.id.portBadge);
        mdnsLabel = findViewById(R.id.mdnsLabel);
        clientsBadge = findViewById(R.id.clientsBadge);
        protocolTogglesContainer = findViewById(R.id.protocolTogglesContainer);
        ftpSwitch = findViewById(R.id.ftpSwitch);
        dlnaSwitch = findViewById(R.id.dlnaSwitch);
        webdavSwitch = findViewById(R.id.webdavSwitch);
        idleMessageText = findViewById(R.id.idleMessageText);
        endpointsContainer = findViewById(R.id.endpointsContainer);
        alertsBanner = findViewById(R.id.alertsBanner);
        alertsIcon = findViewById(R.id.alertsIcon);
        alertsText = findViewById(R.id.alertsText);
        toggleButton = findViewById(R.id.toggleServerButton);

        permissionsCard = findViewById(R.id.permissionsCard);
        storagePermButton = findViewById(R.id.storagePermButton);
        batteryPermButton = findViewById(R.id.batteryPermButton);

        folderCountText = findViewById(R.id.folderCountText);
        emptyFoldersCard = findViewById(R.id.emptyFoldersCard);
        foldersContainer = findViewById(R.id.foldersContainer);

        if (IS_FULL_FLAVOR) {
            appSubtitleText.setText(R.string.subtitle_full);
            protocolTogglesContainer.setVisibility(View.VISIBLE);
            ftpSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
                if (updatingSwitches) {
                    return;
                }
                config.setFtpEnabled(isChecked);
                renderState(ServerState.getLastState());
            });
            dlnaSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
                if (updatingSwitches) {
                    return;
                }
                config.setDlnaEnabled(isChecked);
                renderState(ServerState.getLastState());
            });
            webdavSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
                if (updatingSwitches) {
                    return;
                }
                config.setWebDavEnabled(isChecked);
                renderState(ServerState.getLastState());
            });
        } else if (BuildConfig.ENABLE_FTP) {
            appSubtitleText.setText(R.string.subtitle_ftp);
            protocolTogglesContainer.setVisibility(View.GONE);
        } else {
            appSubtitleText.setText(R.string.subtitle_dlna);
            protocolTogglesContainer.setVisibility(View.GONE);
        }

        refreshButton.setOnClickListener(v -> {
            if (ServerState.getLastState().status == ServerState.Status.RUNNING) {
                sendRescanIfRunning();
                Toast.makeText(this, R.string.msg_library_rescanned, Toast.LENGTH_SHORT).show();
            }
        });
        settingsButton.setOnClickListener(v -> showServerSettingsDialog());
        toggleButton.setOnClickListener(v -> onToggleServer());
        findViewById(R.id.browseFolderButton).setOnClickListener(v -> openFolderBrowser());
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
        updatePermissionCard();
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

        boolean wantFtp = BuildConfig.ENABLE_FTP && config.isFtpEnabled();
        boolean wantDlna = BuildConfig.ENABLE_DLNA && config.isDlnaEnabled();
        boolean wantWebDav = IS_FULL_FLAVOR && config.isWebDavEnabled();
        if (!wantFtp && !wantDlna && !wantWebDav) {
            Toast.makeText(this, R.string.err_no_protocol, Toast.LENGTH_SHORT).show();
            return;
        }

        requestNotificationsIfNeeded();

        Intent startIntent = new Intent(this, MediaServerService.class)
                .setAction(MediaServerService.ACTION_START);
        ContextCompat.startForegroundService(this, startIntent);
    }

    private void renderState(ServerState.Snapshot state) {
        boolean isRunning = state.status == ServerState.Status.RUNNING;
        boolean isStarting = state.status == ServerState.Status.STARTING;
        boolean isActive = isRunning || isStarting;

        int dotColor;
        int pillBgColor;
        int textColor;

        switch (state.status) {
            case RUNNING:
                statusBadge.setText(R.string.status_running);
                dotColor = ContextCompat.getColor(this, R.color.status_running);
                pillBgColor = ContextCompat.getColor(this, R.color.status_running_bg);
                textColor = dotColor;
                break;
            case STARTING:
                statusBadge.setText(R.string.status_starting);
                dotColor = ContextCompat.getColor(this, R.color.status_starting);
                pillBgColor = ContextCompat.getColor(this, R.color.status_starting_bg);
                textColor = dotColor;
                break;
            case ERROR:
                statusBadge.setText(R.string.status_error);
                dotColor = ContextCompat.getColor(this, R.color.status_error);
                pillBgColor = ContextCompat.getColor(this, R.color.status_error_bg);
                textColor = dotColor;
                break;
            case STOPPED:
            default:
                statusBadge.setText(R.string.status_stopped);
                dotColor = ContextCompat.getColor(this, R.color.status_stopped);
                pillBgColor = ContextCompat.getColor(this, R.color.status_stopped_bg);
                textColor = dotColor;
                break;
        }

        ViewCompat.setBackgroundTintList(statusDot, ColorStateList.valueOf(dotColor));
        ViewCompat.setBackgroundTintList(statusPill, ColorStateList.valueOf(pillBgColor));
        statusBadge.setTextColor(textColor);

        String displayName = isActive ? state.serverName : config.getServerName();
        boolean showFtp = isActive ? state.ftpRunning : (BuildConfig.ENABLE_FTP && config.isFtpEnabled());
        boolean showDlna = isActive ? state.dlnaRunning : (BuildConfig.ENABLE_DLNA && config.isDlnaEnabled());
        boolean showWebDav = isActive ? state.webdavRunning : (IS_FULL_FLAVOR && config.isWebDavEnabled());
        int ftpPort = isActive ? state.ftpPort : config.getFtpPort();
        int dlnaPort = isActive ? state.dlnaPort : config.getDlnaPort();
        int webdavPort = isActive ? state.webdavPort : config.getWebDavPort();

        portBadge.setText(formatPortSummary(showFtp, ftpPort, showDlna, dlnaPort, showWebDav, webdavPort));
        if (IS_FULL_FLAVOR) {
            if ((showFtp || showWebDav) && showDlna) {
                mdnsLabel.setText(getString(R.string.discovery_full_format, displayName));
            } else if (showFtp && showWebDav) {
                mdnsLabel.setText(getString(R.string.discovery_ftp_webdav_format, displayName));
            } else if (showFtp) {
                mdnsLabel.setText(getString(R.string.discovery_ftp_format, displayName));
            } else if (showDlna) {
                mdnsLabel.setText(getString(R.string.discovery_dlna_format, displayName));
            } else if (showWebDav) {
                mdnsLabel.setText(getString(R.string.discovery_webdav_format, displayName));
            } else {
                mdnsLabel.setText(R.string.err_no_protocol);
            }

            updatingSwitches = true;
            ftpSwitch.setChecked(config.isFtpEnabled());
            dlnaSwitch.setChecked(config.isDlnaEnabled());
            webdavSwitch.setChecked(config.isWebDavEnabled());
            updatingSwitches = false;
            ftpSwitch.setEnabled(!isActive);
            dlnaSwitch.setEnabled(!isActive);
            webdavSwitch.setEnabled(!isActive);
            protocolTogglesContainer.setAlpha(isActive ? 0.55f : 1f);
        } else if (BuildConfig.ENABLE_FTP) {
            mdnsLabel.setText(getString(R.string.discovery_ftp_format, displayName));
        } else {
            mdnsLabel.setText(getString(R.string.discovery_dlna_format, displayName));
        }

        refreshButton.setVisibility(isRunning ? View.VISIBLE : View.GONE);
        if (isRunning) {
            clientsBadge.setText(MediaServerService.formatClientStatus(
                    this, state.activeFtpClients, state.activeDlnaStreams, state.activeWebDavClients));
            clientsBadge.setVisibility(View.VISIBLE);
        } else {
            clientsBadge.setVisibility(View.GONE);
        }

        settingsButton.setEnabled(!isActive);
        settingsButton.setAlpha(isActive ? 0.4f : 1f);

        if (isActive) {
            toggleButton.setText(R.string.action_stop_server);
            toggleButton.setIconResource(R.drawable.ic_stop);
            int errorBg = MaterialColors.getColor(toggleButton, com.google.android.material.R.attr.colorError);
            int onError = MaterialColors.getColor(toggleButton, com.google.android.material.R.attr.colorOnError);
            toggleButton.setBackgroundTintList(ColorStateList.valueOf(errorBg));
            toggleButton.setTextColor(onError);
            toggleButton.setIconTint(ColorStateList.valueOf(onError));
        } else {
            toggleButton.setText(R.string.action_start_server);
            toggleButton.setIconResource(R.drawable.ic_play_arrow);
            int primaryBg = MaterialColors.getColor(toggleButton, com.google.android.material.R.attr.colorPrimary);
            int onPrimary = MaterialColors.getColor(toggleButton, com.google.android.material.R.attr.colorOnPrimary);
            toggleButton.setBackgroundTintList(ColorStateList.valueOf(primaryBg));
            toggleButton.setTextColor(onPrimary);
            toggleButton.setIconTint(ColorStateList.valueOf(onPrimary));
        }

        renderEndpoints(state, isRunning);
        renderAlerts(state);
    }

    private String formatPortSummary(
            boolean showFtp,
            int ftpPort,
            boolean showDlna,
            int dlnaPort,
            boolean showWebDav,
            int webdavPort
    ) {
        StringBuilder sb = new StringBuilder();
        if (showFtp) {
            sb.append(':').append(ftpPort);
        }
        if (showDlna) {
            if (sb.length() > 0) {
                sb.append(" \u2022 ");
            }
            sb.append(':').append(dlnaPort);
        }
        if (showWebDav) {
            if (sb.length() > 0) {
                sb.append(" \u2022 ");
            }
            sb.append(':').append(webdavPort);
        }
        return sb.toString();
    }

    private void renderEndpoints(ServerState.Snapshot state, boolean isRunning) {
        endpointsContainer.removeAllViews();
        if (!isRunning) {
            endpointsContainer.setVisibility(View.GONE);
            if (IS_FULL_FLAVOR) {
                idleMessageText.setText(R.string.msg_server_idle_full);
            } else if (BuildConfig.ENABLE_FTP) {
                idleMessageText.setText(R.string.msg_server_idle_ftp);
            } else {
                idleMessageText.setText(R.string.msg_server_idle_dlna);
            }
            idleMessageText.setVisibility(View.VISIBLE);
            return;
        }

        if (state.interfaces.isEmpty()) {
            endpointsContainer.setVisibility(View.GONE);
            StringBuilder proto = new StringBuilder();
            if (state.ftpRunning) {
                proto.append("FTP :").append(state.ftpPort);
            }
            if (state.dlnaRunning) {
                if (proto.length() > 0) {
                    proto.append(", ");
                }
                proto.append("DLNA :").append(state.dlnaPort);
            }
            if (state.webdavRunning) {
                if (proto.length() > 0) {
                    proto.append(", ");
                }
                proto.append("DAV :").append(state.webdavPort);
            }
            idleMessageText.setText(getString(R.string.msg_no_lan_ip_ports, proto.toString()));
            idleMessageText.setVisibility(View.VISIBLE);
            return;
        }

        idleMessageText.setVisibility(View.GONE);
        endpointsContainer.setVisibility(View.VISIBLE);
        LayoutInflater inflater = LayoutInflater.from(this);
        for (NetworkUtils.LanInterface iface : state.interfaces) {
            if (state.ftpRunning) {
                String url = getString(R.string.endpoint_ftp_format, iface.ip, state.ftpPort);
                String badge = IS_FULL_FLAVOR ? (iface.name + " \u2022 FTP") : iface.name;
                addEndpointRow(inflater, badge, url, "FTP URL");
            }
            if (state.dlnaRunning) {
                String url = getString(R.string.endpoint_dlna_format, iface.ip, state.dlnaPort);
                String badge = IS_FULL_FLAVOR ? (iface.name + " \u2022 DLNA") : iface.name;
                addEndpointRow(inflater, badge, url, "DLNA URL");
            }
            if (state.webdavRunning) {
                String url = getString(R.string.endpoint_webdav_format, iface.ip, state.webdavPort);
                String badge = iface.name + " \u2022 DAV";
                addEndpointRow(inflater, badge, url, "WebDAV URL");
            }
        }
    }

    private void addEndpointRow(LayoutInflater inflater, String badgeText, String url, String clipLabel) {
        View row = inflater.inflate(R.layout.item_endpoint, endpointsContainer, false);
        TextView ifaceBadge = row.findViewById(R.id.ifaceBadge);
        TextView endpointUrl = row.findViewById(R.id.endpointUrl);
        ifaceBadge.setText(badgeText);
        endpointUrl.setText(url);
        row.setOnClickListener(v -> copyEndpoint(clipLabel, url));
        endpointsContainer.addView(row);
    }

    private void copyEndpoint(String label, String url) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, url));
            Toast.makeText(this, getString(R.string.msg_copied, url), Toast.LENGTH_SHORT).show();
        }
    }

    private void renderAlerts(ServerState.Snapshot state) {
        boolean hasError = state.errorMessage != null && !state.errorMessage.isEmpty();
        StringBuilder alerts = new StringBuilder();
        if (hasError) {
            alerts.append(state.errorMessage);
        }
        for (String warning : state.warnings) {
            if (alerts.length() > 0) {
                alerts.append('\n');
            }
            alerts.append(warning);
        }

        if (alerts.length() == 0) {
            alertsBanner.setVisibility(View.GONE);
            return;
        }

        int bgColor;
        int fgColor;
        if (hasError) {
            bgColor = MaterialColors.getColor(alertsBanner, com.google.android.material.R.attr.colorErrorContainer);
            fgColor = MaterialColors.getColor(alertsBanner, com.google.android.material.R.attr.colorOnErrorContainer);
        } else {
            bgColor = ContextCompat.getColor(this, R.color.status_starting_bg);
            fgColor = ContextCompat.getColor(this, R.color.status_starting);
        }
        ViewCompat.setBackgroundTintList(alertsBanner, ColorStateList.valueOf(bgColor));
        ImageViewCompat.setImageTintList(alertsIcon, ColorStateList.valueOf(fgColor));
        alertsText.setTextColor(fgColor);
        alertsText.setText(alerts.toString());
        alertsBanner.setVisibility(View.VISIBLE);
    }

    private void renderFolders() {
        foldersContainer.removeAllViews();
        List<String> folders = config.getSharedFolders();
        List<VirtualFileSystem.MountPreview> previews = VirtualFileSystem.previewMounts(folders);

        folderCountText.setText(getString(R.string.folder_count_format, previews.size()));
        emptyFoldersCard.setVisibility(previews.isEmpty() ? View.VISIBLE : View.GONE);

        LayoutInflater inflater = LayoutInflater.from(this);
        int primaryColor = MaterialColors.getColor(foldersContainer, com.google.android.material.R.attr.colorPrimary);
        int errorColor = MaterialColors.getColor(foldersContainer, com.google.android.material.R.attr.colorError);

        for (VirtualFileSystem.MountPreview mount : previews) {
            View card = inflater.inflate(R.layout.item_folder_card, foldersContainer, false);
            ImageView icon = card.findViewById(R.id.folderIcon);
            TextView mountNameTv = card.findViewById(R.id.folderMountName);
            TextView pathTv = card.findViewById(R.id.folderPath);
            TextView warningTv = card.findViewById(R.id.folderWarning);
            MaterialButton deleteBtn = card.findViewById(R.id.deleteFolderButton);

            mountNameTv.setText(mount.displayName);
            pathTv.setText(mount.path);

            if (mount.accessible) {
                icon.setImageResource(R.drawable.ic_folder);
                ImageViewCompat.setImageTintList(icon, ColorStateList.valueOf(primaryColor));
                warningTv.setVisibility(View.GONE);
            } else {
                icon.setImageResource(R.drawable.ic_warning);
                ImageViewCompat.setImageTintList(icon, ColorStateList.valueOf(errorColor));
                warningTv.setVisibility(View.VISIBLE);
            }

            deleteBtn.setOnClickListener(v -> {
                config.removeFolder(mount.path);
                renderFolders();
                sendRescanIfRunning();
            });
            foldersContainer.addView(card);
        }
    }

    private void sendRescanIfRunning() {
        if (ServerState.getLastState().status == ServerState.Status.RUNNING) {
            Intent rescanIntent = new Intent(this, MediaServerService.class)
                    .setAction(MediaServerService.ACTION_RESCAN);
            startService(rescanIntent);
        }
    }

    private void openFolderBrowser() {
        if (!hasStoragePermission()) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.section_permissions)
                    .setMessage(R.string.msg_browse_needs_storage)
                    .setPositiveButton(R.string.action_open_settings, (d, which) -> requestStoragePermission())
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return;
        }
        FolderBrowserDialog.show(this, path -> {
            config.addFolder(path);
            renderFolders();
            sendRescanIfRunning();
        });
    }

    private void showManualPathDialog() {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_add_path, null);
        TextInputLayout inputLayout = view.findViewById(R.id.manualPathInputLayout);
        TextInputEditText input = view.findViewById(R.id.manualPathInput);
        String defaultPath = Environment.getExternalStorageDirectory().getAbsolutePath();
        input.setText(defaultPath);
        input.setSelection(defaultPath.length());

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.action_add_path)
                .setView(view)
                .setPositiveButton(android.R.string.ok, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();

        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String path = input.getText() != null ? input.getText().toString().trim() : "";
            if (path.isEmpty()) {
                inputLayout.setError(getString(R.string.err_empty_path));
                return;
            }
            inputLayout.setError(null);
            config.addFolder(path);
            renderFolders();
            sendRescanIfRunning();
            dialog.dismiss();
        }));
        dialog.show();
    }

    private void showServerSettingsDialog() {
        ServerState.Status status = ServerState.getLastState().status;
        if (status == ServerState.Status.RUNNING || status == ServerState.Status.STARTING) {
            Toast.makeText(this, R.string.settings_disabled_running, Toast.LENGTH_SHORT).show();
            return;
        }

        View view = LayoutInflater.from(this).inflate(R.layout.dialog_server_settings, null);
        TextInputEditText nameInput = view.findViewById(R.id.serverNameInput);
        View ftpPortSection = view.findViewById(R.id.ftpPortSection);
        ChipGroup ftpPortChipGroup = view.findViewById(R.id.ftpPortChipGroup);
        TextInputLayout ftpPortLayout = view.findViewById(R.id.ftpPortInputLayout);
        TextInputEditText ftpPortInput = view.findViewById(R.id.ftpPortInput);
        MaterialSwitch ftpShowVideosSwitch = view.findViewById(R.id.ftpShowVideosSwitch);
        MaterialSwitch ftpShowMusicSwitch = view.findViewById(R.id.ftpShowMusicSwitch);
        MaterialSwitch ftpShowPicturesSwitch = view.findViewById(R.id.ftpShowPicturesSwitch);
        MaterialSwitch ftpShowOtherSwitch = view.findViewById(R.id.ftpShowOtherSwitch);
        TextView ftpCategoriesError = view.findViewById(R.id.ftpCategoriesError);
        View dlnaSettingsSection = view.findViewById(R.id.dlnaSettingsSection);
        ChipGroup dlnaPortChipGroup = view.findViewById(R.id.dlnaPortChipGroup);
        TextInputLayout dlnaPortLayout = view.findViewById(R.id.dlnaPortInputLayout);
        TextInputEditText dlnaPortInput = view.findViewById(R.id.dlnaPortInput);
        MaterialSwitch dlnaShowVideosSwitch = view.findViewById(R.id.dlnaShowVideosSwitch);
        MaterialSwitch dlnaShowMusicSwitch = view.findViewById(R.id.dlnaShowMusicSwitch);
        MaterialSwitch dlnaShowPicturesSwitch = view.findViewById(R.id.dlnaShowPicturesSwitch);
        MaterialSwitch dlnaShowFoldersSwitch = view.findViewById(R.id.dlnaShowFoldersSwitch);
        TextView dlnaCategoriesError = view.findViewById(R.id.dlnaCategoriesError);
        View webdavSettingsSection = view.findViewById(R.id.webdavSettingsSection);
        ChipGroup webdavPortChipGroup = view.findViewById(R.id.webdavPortChipGroup);
        TextInputLayout webdavPortLayout = view.findViewById(R.id.webdavPortInputLayout);
        TextInputEditText webdavPortInput = view.findViewById(R.id.webdavPortInput);
        MaterialSwitch webdavShowVideosSwitch = view.findViewById(R.id.webdavShowVideosSwitch);
        MaterialSwitch webdavShowMusicSwitch = view.findViewById(R.id.webdavShowMusicSwitch);
        MaterialSwitch webdavShowPicturesSwitch = view.findViewById(R.id.webdavShowPicturesSwitch);
        MaterialSwitch webdavShowOtherSwitch = view.findViewById(R.id.webdavShowOtherSwitch);
        TextView webdavCategoriesError = view.findViewById(R.id.webdavCategoriesError);
        ChipGroup idleTimeoutChipGroup = view.findViewById(R.id.idleTimeoutChipGroup);
        TextInputLayout idleTimeoutInput = view.findViewById(R.id.idleTimeoutInput);
        TextInputEditText idleTimeoutEditText = view.findViewById(R.id.idleTimeoutEditText);

        nameInput.setText(config.getServerName());
        int savedIdleTimeout = config.getIdleTimeoutMinutes();
        int initialIdleChip = idleTimeoutToChipId(savedIdleTimeout);
        boolean isCustomIdle = initialIdleChip == R.id.chipIdleCustom;
        idleTimeoutChipGroup.check(initialIdleChip);
        idleTimeoutInput.setVisibility(isCustomIdle ? View.VISIBLE : View.GONE);
        idleTimeoutInput.setError(null);
        if (isCustomIdle) {
            String customText = String.valueOf(savedIdleTimeout);
            idleTimeoutEditText.setText(customText);
            idleTimeoutEditText.setSelection(customText.length());
        } else {
            idleTimeoutEditText.setText("");
        }
        idleTimeoutChipGroup.setOnCheckedStateChangeListener((group, checkedIds) -> {
            boolean customSelected = !checkedIds.isEmpty() && checkedIds.get(0) == R.id.chipIdleCustom;
            idleTimeoutInput.setVisibility(customSelected ? View.VISIBLE : View.GONE);
            if (!customSelected) {
                idleTimeoutInput.setError(null);
            }
        });
        if (BuildConfig.ENABLE_FTP) {
            ftpPortSection.setVisibility(View.VISIBLE);
            int savedFtpPort = config.getFtpPort();
            int initialFtpChip = ftpPortToChipId(savedFtpPort);
            ftpPortInput.setText(String.valueOf(savedFtpPort));
            ftpPortChipGroup.check(initialFtpChip);
            ftpPortLayout.setVisibility(initialFtpChip == R.id.chipFtpPortCustom ? View.VISIBLE : View.GONE);
            ftpPortChipGroup.setOnCheckedStateChangeListener((group, checkedIds) -> {
                boolean isCustom = !checkedIds.isEmpty() && checkedIds.get(0) == R.id.chipFtpPortCustom;
                ftpPortLayout.setVisibility(isCustom ? View.VISIBLE : View.GONE);
                if (!isCustom) {
                    ftpPortLayout.setError(null);
                }
            });
            ftpShowVideosSwitch.setChecked(config.isFtpShowVideos());
            ftpShowMusicSwitch.setChecked(config.isFtpShowMusic());
            ftpShowPicturesSwitch.setChecked(config.isFtpShowPictures());
            ftpShowOtherSwitch.setChecked(config.isFtpShowOther());
            ftpCategoriesError.setVisibility(View.GONE);

            CompoundButton.OnCheckedChangeListener clearFtpCategoryError = (buttonView, isChecked) -> {
                if (isChecked) {
                    ftpCategoriesError.setVisibility(View.GONE);
                }
            };
            ftpShowVideosSwitch.setOnCheckedChangeListener(clearFtpCategoryError);
            ftpShowMusicSwitch.setOnCheckedChangeListener(clearFtpCategoryError);
            ftpShowPicturesSwitch.setOnCheckedChangeListener(clearFtpCategoryError);
            ftpShowOtherSwitch.setOnCheckedChangeListener(clearFtpCategoryError);
        } else {
            ftpPortSection.setVisibility(View.GONE);
        }

        if (BuildConfig.ENABLE_DLNA) {
            dlnaSettingsSection.setVisibility(View.VISIBLE);
            int savedDlnaPort = config.getDlnaPort();
            int initialDlnaChip = dlnaPortToChipId(savedDlnaPort);
            dlnaPortInput.setText(String.valueOf(savedDlnaPort));
            dlnaPortChipGroup.check(initialDlnaChip);
            dlnaPortLayout.setVisibility(initialDlnaChip == R.id.chipDlnaPortCustom ? View.VISIBLE : View.GONE);
            dlnaPortChipGroup.setOnCheckedStateChangeListener((group, checkedIds) -> {
                boolean isCustom = !checkedIds.isEmpty() && checkedIds.get(0) == R.id.chipDlnaPortCustom;
                dlnaPortLayout.setVisibility(isCustom ? View.VISIBLE : View.GONE);
                if (!isCustom) {
                    dlnaPortLayout.setError(null);
                }
            });
            dlnaShowVideosSwitch.setChecked(config.isDlnaShowVideos());
            dlnaShowMusicSwitch.setChecked(config.isDlnaShowMusic());
            dlnaShowPicturesSwitch.setChecked(config.isDlnaShowPictures());
            dlnaShowFoldersSwitch.setChecked(config.isDlnaShowFolders());
            dlnaCategoriesError.setVisibility(View.GONE);

            CompoundButton.OnCheckedChangeListener clearCategoryError = (buttonView, isChecked) -> {
                if (isChecked) {
                    dlnaCategoriesError.setVisibility(View.GONE);
                }
            };
            dlnaShowVideosSwitch.setOnCheckedChangeListener(clearCategoryError);
            dlnaShowMusicSwitch.setOnCheckedChangeListener(clearCategoryError);
            dlnaShowPicturesSwitch.setOnCheckedChangeListener(clearCategoryError);
            dlnaShowFoldersSwitch.setOnCheckedChangeListener(clearCategoryError);
        } else {
            dlnaSettingsSection.setVisibility(View.GONE);
        }

        if (IS_FULL_FLAVOR) {
            webdavSettingsSection.setVisibility(View.VISIBLE);
            int savedWebDavPort = config.getWebDavPort();
            int initialWebDavChip = webdavPortToChipId(savedWebDavPort);
            webdavPortInput.setText(String.valueOf(savedWebDavPort));
            webdavPortChipGroup.check(initialWebDavChip);
            webdavPortLayout.setVisibility(initialWebDavChip == R.id.chipWebDavPortCustom ? View.VISIBLE : View.GONE);
            webdavPortChipGroup.setOnCheckedStateChangeListener((group, checkedIds) -> {
                boolean isCustom = !checkedIds.isEmpty() && checkedIds.get(0) == R.id.chipWebDavPortCustom;
                webdavPortLayout.setVisibility(isCustom ? View.VISIBLE : View.GONE);
                if (!isCustom) {
                    webdavPortLayout.setError(null);
                }
            });
            webdavShowVideosSwitch.setChecked(config.isWebDavShowVideos());
            webdavShowMusicSwitch.setChecked(config.isWebDavShowMusic());
            webdavShowPicturesSwitch.setChecked(config.isWebDavShowPictures());
            webdavShowOtherSwitch.setChecked(config.isWebDavShowOther());
            webdavCategoriesError.setVisibility(View.GONE);

            CompoundButton.OnCheckedChangeListener clearWebDavCategoryError = (buttonView, isChecked) -> {
                if (isChecked) {
                    webdavCategoriesError.setVisibility(View.GONE);
                }
            };
            webdavShowVideosSwitch.setOnCheckedChangeListener(clearWebDavCategoryError);
            webdavShowMusicSwitch.setOnCheckedChangeListener(clearWebDavCategoryError);
            webdavShowPicturesSwitch.setOnCheckedChangeListener(clearWebDavCategoryError);
            webdavShowOtherSwitch.setOnCheckedChangeListener(clearWebDavCategoryError);
        } else {
            webdavSettingsSection.setVisibility(View.GONE);
        }

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.title_server_settings)
                .setView(view)
                .setPositiveButton(R.string.action_save, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();

        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String name = nameInput.getText() != null ? nameInput.getText().toString().trim() : "";

            int ftpPort = config.getFtpPort();
            int dlnaPort = config.getDlnaPort();
            int webdavPort = config.getWebDavPort();
            boolean ftpShowVideos = config.isFtpShowVideos();
            boolean ftpShowMusic = config.isFtpShowMusic();
            boolean ftpShowPictures = config.isFtpShowPictures();
            boolean ftpShowOther = config.isFtpShowOther();
            boolean showVideos = config.isDlnaShowVideos();
            boolean showMusic = config.isDlnaShowMusic();
            boolean showPictures = config.isDlnaShowPictures();
            boolean showFolders = config.isDlnaShowFolders();
            boolean webdavShowVideos = config.isWebDavShowVideos();
            boolean webdavShowMusic = config.isWebDavShowMusic();
            boolean webdavShowPictures = config.isWebDavShowPictures();
            boolean webdavShowOther = config.isWebDavShowOther();
            boolean valid = true;

            if (BuildConfig.ENABLE_FTP) {
                Integer presetFtp = chipIdToFtpPort(ftpPortChipGroup.getCheckedChipId());
                if (presetFtp != null) {
                    ftpPortLayout.setError(null);
                    ftpPort = presetFtp;
                } else {
                    String ftpStr = ftpPortInput.getText() != null ? ftpPortInput.getText().toString().trim() : "";
                    Integer parsedFtp = parseValidPort(ftpStr);
                    if (parsedFtp == null) {
                        ftpPortLayout.setError(getString(R.string.err_invalid_port));
                        valid = false;
                    } else {
                        ftpPortLayout.setError(null);
                        ftpPort = parsedFtp;
                    }
                }

                ftpShowVideos = ftpShowVideosSwitch.isChecked();
                ftpShowMusic = ftpShowMusicSwitch.isChecked();
                ftpShowPictures = ftpShowPicturesSwitch.isChecked();
                ftpShowOther = ftpShowOtherSwitch.isChecked();
                if (!ftpShowVideos && !ftpShowMusic && !ftpShowPictures && !ftpShowOther) {
                    ftpCategoriesError.setVisibility(View.VISIBLE);
                    Toast.makeText(this, R.string.err_ftp_no_category, Toast.LENGTH_SHORT).show();
                    valid = false;
                } else {
                    ftpCategoriesError.setVisibility(View.GONE);
                }
            }

            if (BuildConfig.ENABLE_DLNA) {
                Integer presetDlna = chipIdToDlnaPort(dlnaPortChipGroup.getCheckedChipId());
                if (presetDlna != null) {
                    dlnaPortLayout.setError(null);
                    dlnaPort = presetDlna;
                } else {
                    String dlnaStr = dlnaPortInput.getText() != null ? dlnaPortInput.getText().toString().trim() : "";
                    Integer parsedDlna = parseValidPort(dlnaStr);
                    if (parsedDlna == null) {
                        dlnaPortLayout.setError(getString(R.string.err_invalid_port));
                        valid = false;
                    } else {
                        dlnaPortLayout.setError(null);
                        dlnaPort = parsedDlna;
                    }
                }

                showVideos = dlnaShowVideosSwitch.isChecked();
                showMusic = dlnaShowMusicSwitch.isChecked();
                showPictures = dlnaShowPicturesSwitch.isChecked();
                showFolders = dlnaShowFoldersSwitch.isChecked();
                if (!showVideos && !showMusic && !showPictures && !showFolders) {
                    dlnaCategoriesError.setVisibility(View.VISIBLE);
                    Toast.makeText(this, R.string.err_dlna_no_category, Toast.LENGTH_SHORT).show();
                    valid = false;
                } else {
                    dlnaCategoriesError.setVisibility(View.GONE);
                }
            }

            if (IS_FULL_FLAVOR) {
                Integer presetWebDav = chipIdToWebDavPort(webdavPortChipGroup.getCheckedChipId());
                if (presetWebDav != null) {
                    webdavPortLayout.setError(null);
                    webdavPort = presetWebDav;
                } else {
                    String webdavStr = webdavPortInput.getText() != null ? webdavPortInput.getText().toString().trim() : "";
                    Integer parsedWebDav = parseValidPort(webdavStr);
                    if (parsedWebDav == null) {
                        webdavPortLayout.setError(getString(R.string.err_invalid_port));
                        valid = false;
                    } else {
                        webdavPortLayout.setError(null);
                        webdavPort = parsedWebDav;
                    }
                }

                webdavShowVideos = webdavShowVideosSwitch.isChecked();
                webdavShowMusic = webdavShowMusicSwitch.isChecked();
                webdavShowPictures = webdavShowPicturesSwitch.isChecked();
                webdavShowOther = webdavShowOtherSwitch.isChecked();
                if (!webdavShowVideos && !webdavShowMusic && !webdavShowPictures && !webdavShowOther) {
                    webdavCategoriesError.setVisibility(View.VISIBLE);
                    Toast.makeText(this, R.string.err_webdav_no_category, Toast.LENGTH_SHORT).show();
                    valid = false;
                } else {
                    webdavCategoriesError.setVisibility(View.GONE);
                }
            }

            int idleTimeoutMinutes = config.getIdleTimeoutMinutes();
            Integer presetIdleTimeout = chipIdToIdleTimeout(idleTimeoutChipGroup.getCheckedChipId());
            if (presetIdleTimeout != null) {
                idleTimeoutInput.setError(null);
                idleTimeoutMinutes = presetIdleTimeout;
            } else {
                String idleStr = idleTimeoutEditText.getText() != null
                        ? idleTimeoutEditText.getText().toString().trim()
                        : "";
                Integer parsedIdle = parseValidIdleTimeout(idleStr);
                if (parsedIdle == null) {
                    idleTimeoutInput.setError(getString(R.string.err_invalid_idle_timeout));
                    valid = false;
                } else {
                    idleTimeoutInput.setError(null);
                    idleTimeoutMinutes = parsedIdle;
                }
            }

            if (!valid) {
                return;
            }

            if (BuildConfig.ENABLE_FTP && BuildConfig.ENABLE_DLNA && ftpPort == dlnaPort) {
                if (dlnaPortLayout.getVisibility() == View.VISIBLE) {
                    dlnaPortLayout.setError(getString(R.string.err_ports_collide));
                } else if (ftpPortLayout.getVisibility() == View.VISIBLE) {
                    ftpPortLayout.setError(getString(R.string.err_ports_collide));
                } else {
                    Toast.makeText(this, R.string.err_ports_collide, Toast.LENGTH_SHORT).show();
                }
                return;
            }

            if (IS_FULL_FLAVOR && ftpPort == webdavPort) {
                if (webdavPortLayout.getVisibility() == View.VISIBLE) {
                    webdavPortLayout.setError(getString(R.string.err_webdav_ftp_ports_collide));
                } else if (ftpPortLayout.getVisibility() == View.VISIBLE) {
                    ftpPortLayout.setError(getString(R.string.err_webdav_ftp_ports_collide));
                } else {
                    Toast.makeText(this, R.string.err_webdav_ftp_ports_collide, Toast.LENGTH_SHORT).show();
                }
                return;
            }

            if (IS_FULL_FLAVOR && dlnaPort == webdavPort) {
                if (webdavPortLayout.getVisibility() == View.VISIBLE) {
                    webdavPortLayout.setError(getString(R.string.err_webdav_dlna_ports_collide));
                } else if (dlnaPortLayout.getVisibility() == View.VISIBLE) {
                    dlnaPortLayout.setError(getString(R.string.err_webdav_dlna_ports_collide));
                } else {
                    Toast.makeText(this, R.string.err_webdav_dlna_ports_collide, Toast.LENGTH_SHORT).show();
                }
                return;
            }

            config.setServerName(name.isEmpty() ? ServerConfig.DEFAULT_SERVER_NAME : name);
            config.setIdleTimeoutMinutes(idleTimeoutMinutes);
            if (BuildConfig.ENABLE_FTP) {
                config.setFtpPort(ftpPort);
                config.setFtpShowVideos(ftpShowVideos);
                config.setFtpShowMusic(ftpShowMusic);
                config.setFtpShowPictures(ftpShowPictures);
                config.setFtpShowOther(ftpShowOther);
            }
            if (BuildConfig.ENABLE_DLNA) {
                config.setDlnaPort(dlnaPort);
                config.setDlnaShowVideos(showVideos);
                config.setDlnaShowMusic(showMusic);
                config.setDlnaShowPictures(showPictures);
                config.setDlnaShowFolders(showFolders);
            }
            if (IS_FULL_FLAVOR) {
                config.setWebDavPort(webdavPort);
                config.setWebDavShowVideos(webdavShowVideos);
                config.setWebDavShowMusic(webdavShowMusic);
                config.setWebDavShowPictures(webdavShowPictures);
                config.setWebDavShowOther(webdavShowOther);
            }
            sendRescanIfRunning();
            renderState(ServerState.getLastState());
            dialog.dismiss();
        }));
        dialog.show();
    }

    private static int ftpPortToChipId(int port) {
        switch (port) {
            case 2121:
                return R.id.chipFtpPort2121;
            case 2122:
                return R.id.chipFtpPort2122;
            case 2221:
                return R.id.chipFtpPort2221;
            case 3721:
                return R.id.chipFtpPort3721;
            case 4121:
                return R.id.chipFtpPort4121;
            default:
                return R.id.chipFtpPortCustom;
        }
    }

    private static Integer chipIdToFtpPort(int chipId) {
        if (chipId == R.id.chipFtpPort2121) {
            return 2121;
        }
        if (chipId == R.id.chipFtpPort2122) {
            return 2122;
        }
        if (chipId == R.id.chipFtpPort2221) {
            return 2221;
        }
        if (chipId == R.id.chipFtpPort3721) {
            return 3721;
        }
        if (chipId == R.id.chipFtpPort4121) {
            return 4121;
        }
        return null;
    }

    private static int dlnaPortToChipId(int port) {
        switch (port) {
            case 8200:
                return R.id.chipDlnaPort8200;
            case 8201:
                return R.id.chipDlnaPort8201;
            case 8202:
                return R.id.chipDlnaPort8202;
            case 8282:
                return R.id.chipDlnaPort8282;
            case 9000:
                return R.id.chipDlnaPort9000;
            default:
                return R.id.chipDlnaPortCustom;
        }
    }

    private static Integer chipIdToDlnaPort(int chipId) {
        if (chipId == R.id.chipDlnaPort8200) {
            return 8200;
        }
        if (chipId == R.id.chipDlnaPort8201) {
            return 8201;
        }
        if (chipId == R.id.chipDlnaPort8202) {
            return 8202;
        }
        if (chipId == R.id.chipDlnaPort8282) {
            return 8282;
        }
        if (chipId == R.id.chipDlnaPort9000) {
            return 9000;
        }
        return null;
    }

    private static int webdavPortToChipId(int port) {
        switch (port) {
            case 8080:
                return R.id.chipWebDavPort8080;
            case 8081:
                return R.id.chipWebDavPort8081;
            case 8088:
                return R.id.chipWebDavPort8088;
            case 8888:
                return R.id.chipWebDavPort8888;
            case 9080:
                return R.id.chipWebDavPort9080;
            default:
                return R.id.chipWebDavPortCustom;
        }
    }

    private static Integer chipIdToWebDavPort(int chipId) {
        if (chipId == R.id.chipWebDavPort8080) {
            return 8080;
        }
        if (chipId == R.id.chipWebDavPort8081) {
            return 8081;
        }
        if (chipId == R.id.chipWebDavPort8088) {
            return 8088;
        }
        if (chipId == R.id.chipWebDavPort8888) {
            return 8888;
        }
        if (chipId == R.id.chipWebDavPort9080) {
            return 9080;
        }
        return null;
    }

    private static int idleTimeoutToChipId(int minutes) {
        if (minutes == 0) {
            return R.id.chipIdleOff;
        }
        if (minutes == 30) {
            return R.id.chipIdle30;
        }
        if (minutes == 60) {
            return R.id.chipIdle60;
        }
        if (minutes == 120) {
            return R.id.chipIdle120;
        }
        return R.id.chipIdleCustom;
    }

    private static Integer chipIdToIdleTimeout(int chipId) {
        if (chipId == R.id.chipIdleOff) {
            return 0;
        }
        if (chipId == R.id.chipIdle30) {
            return 30;
        }
        if (chipId == R.id.chipIdle60) {
            return 60;
        }
        if (chipId == R.id.chipIdle120) {
            return 120;
        }
        return null;
    }

    private static Integer parseValidIdleTimeout(String raw) {
        try {
            int minutes = Integer.parseInt(raw);
            return (minutes >= ServerConfig.IDLE_TIMEOUT_MIN_MINUTES
                    && minutes <= ServerConfig.IDLE_TIMEOUT_MAX_MINUTES) ? minutes : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer parseValidPort(String raw) {
        try {
            int port = Integer.parseInt(raw);
            return (port >= 1024 && port <= 65535) ? port : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void updatePermissionCard() {
        boolean hasStorage = hasStoragePermission();
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean ignoringBattery = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());

        if (hasStorage && ignoringBattery) {
            permissionsCard.setVisibility(View.GONE);
            return;
        }

        permissionsCard.setVisibility(View.VISIBLE);
        storagePermButton.setText(hasStorage ? R.string.perm_storage_granted : R.string.perm_storage_grant);
        storagePermButton.setEnabled(!hasStorage);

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
            try {
                startActivity(intent);
            } catch (ActivityNotFoundException e) {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                } catch (ActivityNotFoundException ignored) {
                }
            }
        } else {
            permissionLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE);
        }
    }

    @SuppressLint("BatteryLife")
    private void requestBatteryExemption() {
        Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:" + getPackageName()));
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException ignored) {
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
