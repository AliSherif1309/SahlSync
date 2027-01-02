package com.aly.sahlsync;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.*;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Live remote monitor & control screen for Sahl Sync for PC via Google Drive heartbeat. */
public final class PcMonitorActivity extends Activity {
 @Override protected void attachBaseContext(android.content.Context base) {
  super.attachBaseContext(LocaleHelper.localizedContext(base));
 }

 private final ExecutorService io = Executors.newSingleThreadExecutor();
 private final android.os.Handler refreshHandler = new android.os.Handler(android.os.Looper.getMainLooper());
 private volatile boolean fetching;
 private final Runnable autoRefreshTask = new Runnable() {
  @Override public void run() {
   if (isDestroyed() || isFinishing()) return;
   if (!fetching) refreshFromCloud();
   refreshHandler.postDelayed(this, 15_000L);
  }
 };
 private LinearLayout heroCard, profilesContainer;
 private EditText folderInput;
 private TextView statusBanner;
 private Button pauseResumeBtn;
 private PcStatus current;

 @Override protected void onCreate(Bundle saved) {
  SahlCore.catchCrashes(this);
  super.onCreate(saved);
  LocaleHelper.applyDirection(this);
  if (android.os.Build.VERSION.SDK_INT >= 33) Api33Back.register(this);

  current = PcStatusClient.cached(this);
  buildUi();
  renderStatus(current);
  refreshFromCloud();
 }

 @Override protected void onResume() {
  super.onResume();
  refreshHandler.removeCallbacks(autoRefreshTask);
  refreshHandler.postDelayed(autoRefreshTask, 15_000L);
 }

 @Override protected void onPause() {
  refreshHandler.removeCallbacks(autoRefreshTask);
  super.onPause();
 }

 @Override protected void onDestroy() {
  refreshHandler.removeCallbacksAndMessages(null);
  io.shutdownNow();
  super.onDestroy();
 }

 private void buildUi() {
  LinearLayout root = new LinearLayout(this);
  root.setOrientation(LinearLayout.VERTICAL);
  root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{SahlTheme.TOP, SahlTheme.BOTTOM}));

  // Header
  LinearLayout header = new LinearLayout(this);
  header.setOrientation(LinearLayout.HORIZONTAL);
  header.setGravity(Gravity.CENTER_VERTICAL);
  int hp = SahlTheme.dp(this, 16);
  header.setPadding(hp, SahlTheme.dp(this, 12), hp, SahlTheme.dp(this, 6));
  Button back = SahlTheme.compactSecondary(this, "Back", this::finish);
  LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
  backLp.setMarginEnd(SahlTheme.dp(this, 10));
  header.addView(back, backLp);
  TextView title = SahlTheme.label(this, "PC Cloud Sync", 22, SahlTheme.GOLD);
  header.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
  root.addView(header);

  ScrollView scroll = new ScrollView(this);
  scroll.setFillViewport(true);
  LinearLayout col = new LinearLayout(this);
  col.setOrientation(LinearLayout.VERTICAL);
  col.setPadding(hp, SahlTheme.dp(this, 6), hp, SahlTheme.dp(this, 24));
  scroll.addView(col);
  root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

  statusBanner = SahlTheme.label(this, "", 13, SahlTheme.MUTED);
  col.addView(statusBanner);

  // Hero PC card
  heroCard = SahlTheme.card(this);
  GradientDrawable heroBg = SahlTheme.rounded(this, SahlTheme.PANEL);
  heroBg.setStroke(SahlTheme.dp(this, 1), Color.parseColor("#3B5546"));
  heroCard.setBackground(heroBg);
  col.addView(heroCard);

  // Remote action bar
  LinearLayout actions = new LinearLayout(this);
  actions.setOrientation(LinearLayout.HORIZONTAL);
  LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(-1, -2);
  actLp.topMargin = SahlTheme.dp(this, 4);
  actLp.bottomMargin = SahlTheme.dp(this, 10);
  col.addView(actions, actLp);

  Button refreshBtn = SahlTheme.compactSecondary(this, "Refresh", this::refreshFromCloud);
  Button syncBtn = SahlTheme.compactButton(this, "Sync PC Now", () -> sendRemoteCommand("sync_now"));
  pauseResumeBtn = SahlTheme.compactSecondary(this, "Pause PC", this::togglePauseCommand);
  addWeighted(actions, refreshBtn, 1f, 0, 4);
  addWeighted(actions, syncBtn, 1.2f, 4, 4);
  addWeighted(actions, pauseResumeBtn, 1f, 4, 0);

  // Profile cards list
  col.addView(SahlTheme.label(this, "PC Sync Profiles", 16, SahlTheme.GOLD));
  profilesContainer = new LinearLayout(this);
  profilesContainer.setOrientation(LinearLayout.VERTICAL);
  col.addView(profilesContainer);

  // Google Drive status folder setting
  LinearLayout folderCard = SahlTheme.card(this);
  java.util.List<GoogleAuth.Account> googleAccs = GoogleAuth.accounts(this);
  if (googleAccs.size() > 1) {
   folderCard.addView(SahlTheme.label(this, getString(R.string.pc_monitor_account), 14, SahlTheme.GOLD));
   GoogleAuth.Account active = PcStatusClient.selectedAccount(this);
   Button pickAccount = SahlTheme.compactSecondary(this, active == null ? "" : active.email, () -> {});
   pickAccount.setOnClickListener(v -> {
    String[] labels = new String[googleAccs.size()];
    for (int i = 0; i < googleAccs.size(); i++) labels[i] = googleAccs.get(i).email;
    Tr.builder(this).setTitle(getString(R.string.pc_monitor_account)).setItems(labels, (d, idx) -> {
     GoogleAuth.Account chosen = googleAccs.get(idx);
     PcStatusClient.setSelectedAccount(this, chosen.id);
     pickAccount.setText(chosen.email);
     refreshFromCloud();
    }).setNegativeButton(getString(R.string.ui_77dfd2135f4d), null).show();
   });
   folderCard.addView(pickAccount);
  }
  folderCard.addView(SahlTheme.label(this, "Google Drive status folder", 14, SahlTheme.GOLD));
  folderInput = new EditText(this);
  folderInput.setSingleLine(true);
  folderInput.setText(PcStatusClient.folder(this));
  folderInput.setHint("Work_Hub");
  folderInput.setTextColor(SahlTheme.TEXT);
  folderInput.setHintTextColor(SahlTheme.MUTED);
  folderCard.addView(folderInput);
  folderCard.addView(SahlTheme.compactSecondary(this, "Save folder", () -> {
   PcStatusClient.setFolder(this, folderInput.getText().toString());
   toast("Saved status folder.");
   refreshFromCloud();
  }));
  col.addView(folderCard);

  setContentView(root);
  SahlTheme.applySafeInsets(root, true);
  SahlTheme.applySystemBarAppearance(this);
  Tr.tree(this, root);
 }

 private void addWeighted(LinearLayout row, Button btn, float weight, int startDp, int endDp) {
  LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight);
  lp.setMarginStart(SahlTheme.dp(this, startDp));
  lp.setMarginEnd(SahlTheme.dp(this, endDp));
  row.addView(btn, lp);
 }

 private void renderStatus(PcStatus status) {
  heroCard.removeAllViews();
  profilesContainer.removeAllViews();

  if (status == null) {
   heroCard.addView(SahlTheme.label(this, "No PC status yet", 18, SahlTheme.TEXT));
   heroCard.addView(SahlTheme.label(this, "Enable Phone Remote Monitor in Sahl Sync on your PC and sign in with Google Drive here.", 14, SahlTheme.MUTED));
   pauseResumeBtn.setText(Tr.t(this, "Pause PC"));
   return;
  }

  LinearLayout top = new LinearLayout(this);
  top.setOrientation(LinearLayout.HORIZONTAL);
  top.setGravity(Gravity.CENTER_VERTICAL);
  top.addView(SahlTheme.label(this, status.pcName, 20, SahlTheme.TEXT), new LinearLayout.LayoutParams(0, -2, 1f));
  top.addView(stateBadge(status.overallState));
  heroCard.addView(top);

  long ageMin = status.updatedAgeMinutes(System.currentTimeMillis());
  String updatedText = ageMin < 0 ? status.updatedAt : (ageMin == 0 ? "Updated just now" : "Updated " + ageMin + " min ago");
  String meta = updatedText + "  •  C: " + String.format(Locale.US, "%.1f GB free", status.diskFreeGb);
  if (!status.appVersion.isEmpty()) meta += "  •  v" + status.appVersion;
  heroCard.addView(SahlTheme.label(this, meta, 13, SahlTheme.MUTED));

  ProgressBar heroBar = SahlTheme.progressBar(this);
  heroBar.setVisibility(android.view.View.VISIBLE);
  heroBar.setProgress(status.overallPercent());
  heroBar.setProgressTintList(ColorStateList.valueOf("syncing".equals(status.overallState) ? SahlTheme.GOLD : Color.parseColor("#2ECC71")));
  heroCard.addView(heroBar);
  heroCard.addView(SahlTheme.label(this, status.overallPercent() + "% overall", 13, SahlTheme.GOLD));

  pauseResumeBtn.setText(Tr.t(this, status.paused ? "Resume PC" : "Pause PC"));

  if (status.profiles.isEmpty()) {
   LinearLayout empty = SahlTheme.card(this);
   empty.addView(SahlTheme.label(this, "No active cloud profiles on PC.", 14, SahlTheme.MUTED));
   profilesContainer.addView(empty);
   return;
  }

  for (PcStatus.ProfileStatus p : status.profiles) {
   LinearLayout card = SahlTheme.card(this);
   LinearLayout row = new LinearLayout(this);
   row.setOrientation(LinearLayout.HORIZONTAL);
   row.setGravity(Gravity.CENTER_VERTICAL);
   row.addView(SahlTheme.label(this, p.name, 16, SahlTheme.TEXT), new LinearLayout.LayoutParams(0, -2, 1f));
   row.addView(stateBadge(p.status));
   card.addView(row);

   LinearLayout pills = new LinearLayout(this);
   pills.setOrientation(LinearLayout.HORIZONTAL);
   String modeText = "two_way".equals(p.mode) ? "Two-Way" : ("pull".equals(p.mode) ? "Cloud → Local" : "One-Way");
   pills.addView(SahlTheme.badge(this, modeText, Color.parseColor("#1D3330"), SahlTheme.TEXT));
   if (p.onlineOnlyDehydrate) {
    TextView online = SahlTheme.badge(this, "Online-Only", Color.parseColor("#2D2614"), SahlTheme.GOLD);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
    lp.setMarginStart(SahlTheme.dp(this, 6));
    pills.addView(online, lp);
   }
   card.addView(pills);

   ProgressBar bar = SahlTheme.progressBar(this);
   bar.setVisibility(android.view.View.VISIBLE);
   bar.setProgress((int) Math.round(p.percent));
   card.addView(bar);

   String details = String.format(Locale.US, "%.0f%%  •  %s", p.percent, p.stage);
   if (p.totalGb > 0) details += String.format(Locale.US, "  •  %.2f / %.2f GB", p.uploadedGb, p.totalGb);
   if (p.filesTotal > 0) details += "  •  " + p.filesDone + "/" + p.filesTotal + " files";
   if (!p.speedText.isEmpty()) details += "  •  " + p.speedText;
   if (!p.etaText.isEmpty()) details += "  •  ETA " + p.etaText;
   card.addView(SahlTheme.label(this, details, 12, SahlTheme.MUTED));

   if (!p.lastError.isEmpty()) {
    card.addView(SahlTheme.label(this, p.lastError, 12, Color.parseColor("#EF4444")));
   } else if (!p.currentAction.isEmpty()) {
    card.addView(SahlTheme.label(this, p.currentAction, 12, SahlTheme.TEXT));
   }
   profilesContainer.addView(card);
  }
 }

 private TextView stateBadge(String state) {
  if ("syncing".equals(state)) return SahlTheme.badge(this, "Syncing", Color.parseColor("#102845"), Color.parseColor("#60A5FA"));
  if ("queued".equals(state)) return SahlTheme.badge(this, "Queued", Color.parseColor("#2A2411"), Color.parseColor("#F59E0B"));
  if ("unplugged".equals(state)) return SahlTheme.badge(this, "Unplugged", Color.parseColor("#1E293B"), Color.parseColor("#94A3B8"));
  if ("paused".equals(state)) return SahlTheme.badge(this, "Paused", Color.parseColor("#33250B"), Color.parseColor("#F59E0B"));
  if ("error".equals(state)) return SahlTheme.badge(this, "Attention", Color.parseColor("#3B1518"), Color.parseColor("#EF4444"));
  return SahlTheme.badge(this, "Ready", Color.parseColor("#0F2E22"), Color.parseColor("#2ECC71"));
 }

 private void refreshFromCloud() {
  if (fetching) return;
  fetching = true;
  statusBanner.setText(Tr.t(this, "Checking Google Drive…"));
  io.execute(() -> {
   try {
    PcStatus fetched = PcStatusClient.fetch(getApplicationContext());
    runOnUiThread(() -> {
     fetching = false;
     if (isDestroyed() || isFinishing()) return;
     current = fetched;
     statusBanner.setText("");
     renderStatus(fetched);
    });
   } catch (Exception e) {
    String msg = e.getMessage() == null ? "Could not fetch PC status." : e.getMessage();
    runOnUiThread(() -> {
     fetching = false;
     if (isDestroyed() || isFinishing()) return;
     statusBanner.setText(msg);
    });
   }
  });
 }

 private void togglePauseCommand() {
  boolean paused = current != null && current.paused;
  sendRemoteCommand(paused ? "resume" : "pause");
 }

 private void sendRemoteCommand(String command) {
  statusBanner.setText(Tr.t(this, "Sending command to PC…"));
  io.execute(() -> {
   try {
    PcStatusClient.sendCommand(getApplicationContext(), command);
    runOnUiThread(() -> {
     if (isDestroyed() || isFinishing()) return;
     statusBanner.setText("");
     toast("Command sent: " + command);
    });
   } catch (Exception e) {
    String msg = e.getMessage() == null ? "Could not send command." : e.getMessage();
    runOnUiThread(() -> {
     if (isDestroyed() || isFinishing()) return;
     statusBanner.setText(msg);
     toast(msg);
    });
   }
  });
 }

 private void toast(String text) {
  Toast.makeText(this, Tr.t(this, text), Toast.LENGTH_SHORT).show();
 }
}
