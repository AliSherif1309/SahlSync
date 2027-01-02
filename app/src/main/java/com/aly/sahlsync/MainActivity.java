package com.aly.sahlsync;

import android.app.*;
import android.os.Bundle;
import android.content.*;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import android.graphics.drawable.GradientDrawable;
import androidx.work.*;
import com.microsoft.identity.client.*;
import com.microsoft.identity.client.exception.MsalException;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;

public final class MainActivity extends Activity {
 @Override protected void attachBaseContext(android.content.Context base){super.attachBaseContext(LocaleHelper.localizedContext(base));}
 private final ExecutorService io=Executors.newSingleThreadExecutor();
 private IMultipleAccountPublicClientApplication auth;
 private List<IAccount> accounts=Collections.emptyList();
 private List<GoogleAuth.Account> googleAccounts=Collections.emptyList();
 private final Map<TextView,JSONObject> ownerLabels=new LinkedHashMap<>();
 private LinearLayout content,pairsList,accountsList,tabBar;
 private final ScrollView[] tabPages=new ScrollView[4];
 private int activeTab=0;
 private TextView status,history,lanSummary,settingsStatus,pcSummary,pcBadge;
 private ProgressBar pcBar;
 private LinearLayout unionRow;
 private Button connectButton,connectGoogleButton,disconnectButton;
 private final List<Runnable> unwatch=new ArrayList<>();
 private final android.content.SharedPreferences.OnSharedPreferenceChangeListener historyListener=(prefs,key)->{if("historyVersion".equals(key)||"history".equals(key))runOnUiThread(this::refreshHistory);};
 private String pendingLocal;
 private String pendingWriteTree;
 private String folderQuery="";
 private String openFolder;
 private java.io.File pendingSnapshot;
 private String pendingSnapshotName;
 @Override public void onCreate(Bundle saved){
  SahlCore.catchCrashes(this);
  super.onCreate(saved);LocaleHelper.applyDirection(this);if(android.os.Build.VERSION.SDK_INT>=33)Api33Back.register(this);if(saved!=null){pendingLocal=saved.getString("local");pendingWriteTree=saved.getString("writePair");activeTab=saved.getInt("activeTab",0);folderQuery=saved.getString("folderQuery","");openFolder=saved.getString("openFolder");editingPair=saved.getString("editingPair");}
  if(saved!=null){String cached=saved.getString("snapshot");if(cached!=null){java.io.File file=new java.io.File(cached);try{if(file.getCanonicalFile().getParentFile().equals(getCacheDir().getCanonicalFile()))pendingSnapshot=file;}catch(java.io.IOException ignored){}}pendingSnapshotName=saved.getString("snapshotName");}
  Store.prefs(this).registerOnSharedPreferenceChangeListener(historyListener);
  googleAccounts=GoogleAuth.accounts(this);
  draw();
  if(saved==null){
   if(!Store.prefs(this).getBoolean("setupSeen",false))showBackgroundSetup();
   else offerBackgroundSetupForExistingSchedules();
  }
  if(Auth.configured())io.execute(()->{try{IMultipleAccountPublicClientApplication app=Auth.open(getApplicationContext());runOnUiThread(()->{if(isDestroyed()||isFinishing()||io.isShutdown())return;auth=app;loadAccount();});}catch(Exception e){runOnUiThread(()->{if(!isDestroyed()&&!isFinishing())updateAccountStatus();});}});
 }
 @Override protected void onResume(){super.onResume();refreshHealth();BackupNotifications.refreshStatus(this);googleAccounts=GoogleAuth.accounts(this);refreshAccountsTab();refreshSettingsStatus();refreshUnion();refreshPcCard();if(auth!=null)loadAccount();
  UpdateCheckReceiver.schedule(this);if(!updateCheckedThisRun){updateCheckedThisRun=true;checkForUpdates(null);}}
 private void offerBackgroundSetupForExistingSchedules(){
  if(backgroundAllowed()||Store.prefs(this).getBoolean("backgroundSetupOffered",false))return;
  try{
   JSONArray pairs=Store.pairs(this);
   for(int index=0;index<pairs.length();index++){
    JSONObject pair=pairs.getJSONObject(index);
    if(pair.optBoolean("daily")||pair.optInt("scheduleMode")>=2
     ||(pair.optInt("scheduleMode")==1&&pair.optLong("scheduleDate")>System.currentTimeMillis())){
     offerBackgroundSetup();
     break;
    }
   }
  }catch(Exception ignored){/* draw() reports unreadable folder settings. */}
 }

 private boolean backgroundAllowed(){
  return getSystemService(android.os.PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
 }

 private void offerBackgroundSetup(){
  if(backgroundAllowed())return;
  Store.prefs(this).edit().putBoolean("backgroundSetupOffered",true).apply();
  Tr.builder(this).setTitle(getString(R.string.ui_2577a8379120))
   .setMessage("Some phones block OneDrive connections when Sahl Sync is in the background. Allow background backups to help your schedules run. This setting applies to Sahl Sync only.")
   .setNegativeButton(getString(R.string.ui_e45714907316),null)
   .setPositiveButton(getString(R.string.ui_2e02623966f9),(dialog,button)->openBackgroundPermission()).show();
 }

 private void openBackgroundPermission(){
  try{
   startActivity(new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
    Uri.fromParts("package",getPackageName(),null)));
  }catch(ActivityNotFoundException|SecurityException unavailable){
   try{
    startActivity(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
   }catch(ActivityNotFoundException|SecurityException ignored){
    message("In Android Settings, search for Battery optimization and allow Sahl Sync to run in the background.");
   }
  }
 }

 private SahlTheme.SahlDialog healthDialog;
 private LinearLayout healthForm;
 private String healthLanPair;
 private void showBackgroundSetup(){
  Store.prefs(this).edit().putBoolean("setupSeen",true).apply();
  LinearLayout form=new LinearLayout(this);
  form.setOrientation(LinearLayout.VERTICAL);
  int pad=SahlTheme.dp(this,20);
  form.setPadding(pad,pad,pad,pad);
  form.addView(SahlTheme.label(this,"Allow notifications for backup results and an optional pinned status. Folder access is requested when you choose a backup folder.",15,SahlTheme.TEXT));
  CheckBox results=new CheckBox(this);
  results.setText(getString(R.string.ui_1e6ec9dcf764));
  results.setChecked(Store.prefs(this).getBoolean("backupResults",true));
  form.addView(results);
  CheckBox pinned=new CheckBox(this);
  pinned.setText(getString(R.string.ui_fedd4b8cf84a));
  pinned.setChecked(Store.prefs(this).getBoolean("pinnedStatus",false));
  form.addView(pinned);
  healthForm=new LinearLayout(this);healthForm.setOrientation(LinearLayout.VERTICAL);form.addView(healthForm);
  refreshHealth();
  healthDialog=new SahlTheme.DialogBuilder(this).setTitle(getString(R.string.health_title)).setView(form)
   .setPositiveButton(getString(R.string.ui_efc007a393f6),(d,w)->saveNotificationOptions(results.isChecked(),pinned.isChecked())).show();
  healthDialog.setOnDismissListener(d->{healthDialog=null;healthForm=null;});
 }
 private void healthRow(int title,boolean ok,Runnable fix){
  healthForm.addView(SahlTheme.label(this,getString(title)+": "+getString(ok?R.string.health_ok:R.string.health_attention),15,SahlTheme.TEXT));
  if(!ok)healthForm.addView(SahlTheme.secondary(this,getString(R.string.health_fix),fix));
 }
 private void healthSettings(String action){
  try{startActivity(new Intent(action,Uri.fromParts("package",getPackageName(),null)));}
  catch(ActivityNotFoundException|SecurityException e){message(getString(R.string.health_settings_unavailable));}
 }
 private void refreshHealth(){
  if(healthForm==null)return;healthForm.removeAllViews();
  healthRow(R.string.health_notifications,BackupNotifications.permitted(this),()->{
   if(android.os.Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
    requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},610);
   else healthSettings(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
  });
  healthRow(R.string.health_battery,backgroundAllowed(),this::openBackgroundPermission);
  healthForm.addView(SahlTheme.label(this,getString(R.string.health_oem),14,SahlTheme.MUTED));
  android.net.ConnectivityManager network=getSystemService(android.net.ConnectivityManager.class);
  boolean restricted=android.os.Build.VERSION.SDK_INT>=24&&network!=null&&network.getRestrictBackgroundStatus()==android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED;
  healthRow(R.string.health_data,!restricted,()->healthSettings(android.provider.Settings.ACTION_IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS));
  try{
   JSONArray pairs=Store.pairs(this);
   for(int i=0;i<pairs.length();i++){JSONObject pair=pairs.getJSONObject(i);if(!pair.optBoolean("enabled",true))continue;
    folderHealth(pair.optString("name"),pair.optString("local"),SyncDirection.from(pair.optString("direction")),()->{editingPair=pair.optString("id");pickPhoneFolder(45,null);});
   }
   for(LanPairs.Pair pair:LanPairs.open(this).list()){
    if(!pair.ready())continue;
    folderHealth(pair.name,pair.tree,SyncDirection.from(pair.mode),()->{healthLanPair=pair.id;pickPhoneFolder(46,null);});
   }
  }catch(Exception error){healthForm.addView(SahlTheme.label(this,getString(R.string.health_unavailable),14,SahlTheme.MUTED));}
 }
 private void folderHealth(String name,String tree,SyncDirection direction,Runnable select){
  boolean read=false,write=false,available=false;
  for(android.content.UriPermission grant:getContentResolver().getPersistedUriPermissions())if(grant.getUri().toString().equals(tree)){read=grant.isReadPermission();write=grant.isWritePermission();}
  if(read)try{
   Uri uri=Uri.parse(tree);Uri document=android.provider.DocumentsContract.buildDocumentUriUsingTree(uri,android.provider.DocumentsContract.getTreeDocumentId(uri));
   try(android.database.Cursor cursor=getContentResolver().query(document,new String[]{android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID},null,null,null)){available=cursor!=null&&cursor.moveToFirst();}
  }catch(Exception ignored){}
  SyncHealthCheck.GrantStatus state=SyncHealthCheck.folderGrant(direction,read,write,available);
  healthForm.addView(SahlTheme.label(this,name+": "+getString(state==SyncHealthCheck.GrantStatus.OK?R.string.health_ok:R.string.health_folder_missing),14,SahlTheme.TEXT));
  if(state!=SyncHealthCheck.GrantStatus.OK)healthForm.addView(SahlTheme.secondary(this,getString(R.string.health_reselect),select));
 }

 private void configDocument(int request,Uri uri){
  io.execute(()->{
   try{
    if(request==71){
     JSONArray lan=new JSONArray();for(LanPairs.Pair pair:LanPairs.open(this).list())lan.put(new JSONObject().put("name",pair.name).put("mode",pair.mode).put("deletions",pair.deletions).put("autoMinutes",pair.autoMinutes).put("autoTime",pair.autoTime).put("autoCharging",pair.autoCharging));
     byte[] bytes=SettingsBackup.exportConfig(Store.pairs(this),lan).toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8);
     try(java.io.OutputStream out=getContentResolver().openOutputStream(uri,"wt")){if(out==null)throw new java.io.IOException();out.write(bytes);}
     runOnUiThread(()->message(getString(R.string.config_exported)));return;
    }
    java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();
    try(java.io.InputStream in=getContentResolver().openInputStream(uri)){
     if(in==null)throw new java.io.IOException();byte[] block=new byte[8192];int n;
     while((n=in.read(block))!=-1){if(bytes.size()+n>2097152)throw new java.io.IOException();bytes.write(block,0,n);}
    }
    JSONObject config=SettingsBackup.parse(bytes.toString("UTF-8"));
    runOnUiThread(()->{
     if(isDestroyed()||isFinishing())return;
     new SahlTheme.DialogBuilder(this).setTitle(getString(R.string.config_import)).setMessage(getString(R.string.config_summary,config.optJSONArray("cloudPairs").length(),config.optJSONArray("lanPairs").length()))
      .setNegativeButton(getString(R.string.ui_77dfd2135f4d),null).setPositiveButton(getString(R.string.config_apply),(d,w)->applyConfig(config)).show();
    });
   }catch(Exception error){runOnUiThread(()->message(getString(R.string.config_error)));}
  });
 }
 private void applyConfig(JSONObject config){
  io.execute(()->{
   try{
    JSONArray cloud=config.getJSONArray("cloudPairs"),lan=config.getJSONArray("lanPairs");
    for(int i=0;i<cloud.length();i++){
     JSONObject pair=new JSONObject(cloud.getJSONObject(i).toString()).put("id",UUID.randomUUID().toString()).put("local","").put("account","").put("accountLabel","").put("enabled",false).put("needsRebinding",true).put("scheduleGeneration","");
     Store.add(this,pair);
    }
    LanPairs pairs=LanPairs.open(this);
    for(int i=0;i<lan.length();i++){
     JSONObject value=lan.getJSONObject(i);LanPairs.Pair pair=pairs.add(value.getString("name"));pair.mode=value.getString("mode");pair.deletions=value.optBoolean("deletions",true);pair.autoMinutes=value.optInt("autoMinutes");pair.autoTime=value.optInt("autoTime",-1);pair.autoCharging=value.optBoolean("autoCharging");pairs.update(pair);
    }
    runOnUiThread(()->{draw();message(getString(R.string.config_imported));});
   }catch(Exception error){runOnUiThread(()->message(getString(R.string.config_error)));}
  });
 }
 private void saveNotificationOptions(boolean results,boolean pinned){
  Store.prefs(this).edit().putBoolean("backupResults",results).putBoolean("pinnedStatus",pinned).apply();
  BackupNotifications.refreshStatus(this);
 }

 @Override public void onRequestPermissionsResult(int requestCode,String[] permissions,int[] results){
  super.onRequestPermissionsResult(requestCode,permissions,results);
  if(requestCode==610){BackupNotifications.refreshStatus(this);refreshHealth();}
 }
 private static boolean updateCheckedThisRun=false;

 /** Sahl Adhan way: checks on open, clear result on manual check, "Update now" downloads the APK in the browser. */
 private void checkForUpdates(Button button){
  boolean manual=button!=null;
  if(manual){button.setEnabled(false);button.setText("Checking...");}
  io.execute(()->{
   ReleaseUpdates.Release found=null;boolean failed=false;
   try{found=ReleaseUpdates.latest();}catch(Exception error){failed=true;}
   ReleaseUpdates.Release newest=found;boolean error=failed;
   runOnUiThread(()->{
    if(isFinishing()||isDestroyed())return;
    if(manual){button.setEnabled(true);button.setText(getString(R.string.ui_736b9062b336));}
    if(error){if(manual)message("Could not check GitHub for updates. Check your connection and try again.");return;}
    if(newest==null||newest.code<=BuildConfig.VERSION_CODE){if(manual)message("You have the latest version (v"+BuildConfig.VERSION_NAME+")");return;}
    offerUpdate(newest);
   });
  });
 }

 private void offerUpdate(ReleaseUpdates.Release newest){
  Tr.builder(this).setTitle("New version available: v"+newest.version)
   .setMessage(newest.notes.isEmpty()?"A new version of Sahl Sync is ready.":newest.notes)
   .setNegativeButton(getString(R.string.ui_56e2f5d3634e),null)
   .setPositiveButton("Update now",(dialog,which)->{
    try{
     startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(newest.apkUrl)));
     android.widget.Toast.makeText(this,"Downloading in your browser — tap the download when it finishes to install",android.widget.Toast.LENGTH_LONG).show();
    }catch(ActivityNotFoundException error){message("Open this link in a browser: "+newest.apkUrl);}
   }).show();
 }

 private static final class CloudAccount {
  final SyncProvider provider;
  final String id,label;
  final IAccount msal;
  CloudAccount(SyncProvider provider,String id,String label,IAccount msal){
   this.provider=provider;this.id=id;this.label=label;this.msal=msal;
  }
 }

 private void loadAccount(){
  if(isDestroyed()||isFinishing()||io.isShutdown())return;
  googleAccounts=GoogleAuth.accounts(this);
  IMultipleAccountPublicClientApplication session=auth;
  if(session==null){refreshAccountsTab();return;}
  io.execute(()->{
   try{
    List<IAccount> loaded=session.getAccounts();
    runOnUiThread(()->{
     if(isDestroyed()||isFinishing())return;
     accounts=new ArrayList<>(loaded);
     refreshAccountsTab();
    });
   }catch(Exception e){runOnUiThread(()->{if(!isDestroyed())updateAccountStatus();});}
  });
 }

 private void updateAccountStatus(){
  if(status==null)return;
  int ms=accounts.size(),gd=googleAccounts.size();
  if(ms==0&&gd==0){
   if(!Auth.configured()&&!GoogleAuth.configured())status.setText(getString(R.string.ui_3241af6a1331));
   else status.setText(getString(R.string.ui_325d5d5f5cf8));
   return;
  }
  List<String> parts=new ArrayList<>();
  if(ms>0)parts.add(ms+" Microsoft account"+(ms==1?"":"s"));
  if(gd>0)parts.add(gd+" Google Drive account"+(gd==1?"":"s"));
  status.setText("Connected: "+String.join(", ",parts));
 }

 private IAccount connectedAccount(String id){
  for(IAccount candidate:accounts)if(id.equals(candidate.getId()))return candidate;
  return null;
 }

 private String accountLabel(IAccount account){
  String username=account.getUsername();
  return username==null||username.isEmpty()?"Microsoft account":username;
 }

 private List<CloudAccount> allCloudAccounts(){
  List<CloudAccount> list=new ArrayList<>();
  for(IAccount a:accounts)list.add(new CloudAccount(SyncProvider.ONEDRIVE,a.getId(),accountLabel(a),a));
  for(GoogleAuth.Account g:googleAccounts)list.add(new CloudAccount(SyncProvider.GOOGLE_DRIVE,g.id,g.email,null));
  return list;
 }

 private void selectCloudAccount(String title,boolean autoSelect,java.util.function.Consumer<CloudAccount> action){
  List<CloudAccount> choices=allCloudAccounts();
  if(choices.isEmpty()){message(getString(R.string.ui_633f5700a37b));return;}
  if(autoSelect&&choices.size()==1){action.accept(choices.get(0));return;}
  String[] labels=new String[choices.size()];
  for(int i=0;i<labels.length;i++){
   CloudAccount c=choices.get(i);
   labels[i]="["+c.provider.displayName+"] "+c.label;
  }
  Tr.builder(this).setTitle(title).setItems(labels,(dialog,index)->action.accept(choices.get(index)))
   .setNegativeButton(getString(R.string.ui_77dfd2135f4d),null).show();
 }
 private LinearLayout card(LinearLayout parent,String title){
  LinearLayout card=SahlTheme.card(this);
  LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=SahlTheme.dp(this,14);parent.addView(card,lp);
  card.addView(SahlTheme.label(this,title,20,SahlTheme.TEXT));
  return card;
 }

 private ScrollView makeTabPage(LinearLayout container){
  ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);
  scroll.addView(container);
  return scroll;
 }

 private LinearLayout makeTabColumn(){
  LinearLayout col=new LinearLayout(this);col.setOrientation(LinearLayout.VERTICAL);col.setFocusableInTouchMode(true);
  int p=SahlTheme.dp(this,16);col.setPadding(p,p,p,p);
  return col;
 }

 private void draw(){
  ownerLabels.clear();
  for(Runnable remove:unwatch)remove.run();unwatch.clear();

  LinearLayout root=new LinearLayout(this);
  root.setOrientation(LinearLayout.VERTICAL);
  root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{SahlTheme.TOP,SahlTheme.BOTTOM}));

  LinearLayout header=new LinearLayout(this);
  header.setOrientation(LinearLayout.VERTICAL);
  int hp=SahlTheme.dp(this,18);
  header.setPadding(hp,SahlTheme.dp(this,12),hp,SahlTheme.dp(this,6));
  header.addView(SahlTheme.label(this,getString(R.string.ui_6a0502b7fb9d),26,SahlTheme.TEXT));
  header.addView(SahlTheme.label(this,getString(R.string.ui_6459f2e570c1),14,SahlTheme.MUTED));
  root.addView(header);

  FrameLayout pager=new FrameLayout(this);
  LinearLayout.LayoutParams pagerLp=new LinearLayout.LayoutParams(-1,0,1f);
  root.addView(pager,pagerLp);

  // Tab 0: Syncs
  LinearLayout syncsCol=makeTabColumn();
  tabPages[0]=makeTabPage(syncsCol);
  pager.addView(tabPages[0]);

  batteryBanner=new LinearLayout(this);
  batteryBanner.setOrientation(LinearLayout.VERTICAL);
  GradientDrawable warnBg=SahlTheme.rounded(this,android.graphics.Color.parseColor("#2A2210"));
  warnBg.setStroke(SahlTheme.dp(this,1),android.graphics.Color.parseColor("#B48828"));
  batteryBanner.setBackground(warnBg);
  int bp=SahlTheme.dp(this,14);batteryBanner.setPadding(bp,bp,bp,bp);
  LinearLayout.LayoutParams bannerLp=new LinearLayout.LayoutParams(-1,-2);bannerLp.bottomMargin=SahlTheme.dp(this,12);
  batteryBanner.addView(SahlTheme.label(this,getString(R.string.battery_banner_title),15,SahlTheme.GOLD));
  batteryBanner.addView(SahlTheme.label(this,getString(R.string.battery_banner_body),13,SahlTheme.MUTED));
  LinearLayout bannerActions=new LinearLayout(this);bannerActions.setOrientation(LinearLayout.HORIZONTAL);
  Button allowBg=SahlTheme.compactButton(this,getString(R.string.battery_banner_action),this::openBackgroundPermission);
  Button dismissBg=SahlTheme.compactSecondary(this,getString(R.string.ui_56e2f5d3634e),()->{batteryBannerDismissed=true;updateBatteryBanner();});
  LinearLayout.LayoutParams allowLp=new LinearLayout.LayoutParams(0,-2,1.3f);allowLp.setMarginEnd(SahlTheme.dp(this,6));
  LinearLayout.LayoutParams disLp=new LinearLayout.LayoutParams(0,-2,0.8f);disLp.setMarginStart(SahlTheme.dp(this,6));
  bannerActions.addView(allowBg,allowLp);bannerActions.addView(dismissBg,disLp);
  batteryBanner.addView(bannerActions);
  syncsCol.addView(batteryBanner,bannerLp);

  LinearLayout pcCard=SahlTheme.card(this);
  GradientDrawable pcBg=SahlTheme.rounded(this,SahlTheme.PANEL);
  pcBg.setStroke(SahlTheme.dp(this,1),android.graphics.Color.parseColor("#3B5546"));
  pcCard.setBackground(pcBg);
  LinearLayout.LayoutParams pcLp=new LinearLayout.LayoutParams(-1,-2);pcLp.bottomMargin=SahlTheme.dp(this,14);
  syncsCol.addView(pcCard,pcLp);
  LinearLayout pcTop=new LinearLayout(this);pcTop.setOrientation(LinearLayout.HORIZONTAL);pcTop.setGravity(Gravity.CENTER_VERTICAL);
  pcTop.addView(SahlTheme.label(this,"PC Cloud Sync",18,SahlTheme.GOLD),new LinearLayout.LayoutParams(0,-2,1f));
  pcBadge=SahlTheme.badge(this,"Ready",android.graphics.Color.parseColor("#0F2E22"),android.graphics.Color.parseColor("#2ECC71"));
  pcTop.addView(pcBadge);
  pcCard.addView(pcTop);
  pcSummary=SahlTheme.label(this,"No PC status yet",13,SahlTheme.MUTED);pcCard.addView(pcSummary);
  pcBar=SahlTheme.progressBar(this);pcBar.setVisibility(View.VISIBLE);pcCard.addView(pcBar);
  LinearLayout pcActions=new LinearLayout(this);pcActions.setOrientation(LinearLayout.HORIZONTAL);
  Button openPc=SahlTheme.compactButton(this,"Open PC monitor",()->startActivity(new Intent(this,PcMonitorActivity.class)));
  Button refreshPc=SahlTheme.compactSecondary(this,"Refresh",this::fetchPcStatusBackground);
  LinearLayout.LayoutParams openLp=new LinearLayout.LayoutParams(0,-2,1.3f);openLp.setMarginEnd(SahlTheme.dp(this,6));
  LinearLayout.LayoutParams refLp=new LinearLayout.LayoutParams(0,-2,1f);refLp.setMarginStart(SahlTheme.dp(this,6));
  pcActions.addView(openPc,openLp);pcActions.addView(refreshPc,refLp);
  pcCard.addView(pcActions);
  refreshPcCard();

  LinearLayout pairsCard=card(syncsCol,"Folder backups");
  pairsCard.addView(SahlTheme.label(this,getString(R.string.ui_1d9782080da6),14,SahlTheme.MUTED));
  LinearLayout pairsTopActions=new LinearLayout(this);pairsTopActions.setOrientation(LinearLayout.HORIZONTAL);
  Button addFolderBtn=SahlTheme.button(this,getString(R.string.ui_2f947e5ef4ca),()->{
   if(allCloudAccounts().isEmpty()){message(getString(R.string.ui_633f5700a37b));selectTab(1);return;}
   pickPhoneFolder(42,null);
  });
  syncAllCloudBtn=SahlTheme.secondary(this,getString(R.string.sync_all_cloud),this::syncAllCloudPairs);
  syncAllCloudBtn.setVisibility(View.GONE);
  LinearLayout.LayoutParams addLp=new LinearLayout.LayoutParams(0,-2,1.2f);addLp.setMarginEnd(SahlTheme.dp(this,6));
  LinearLayout.LayoutParams allLp=new LinearLayout.LayoutParams(0,-2,1f);allLp.setMarginStart(SahlTheme.dp(this,6));
  pairsTopActions.addView(addFolderBtn,addLp);pairsTopActions.addView(syncAllCloudBtn,allLp);
  pairsCard.addView(pairsTopActions);
  EditText search=new EditText(this);
  search.setSingleLine(true);
  search.setHint(Tr.t(this,getString(R.string.ui_857084b99c2d)));
  search.setText(folderQuery);
  search.setTextColor(SahlTheme.TEXT);
  search.setHintTextColor(SahlTheme.MUTED);
  pairsCard.addView(search);
  pairsList=new LinearLayout(this);
  pairsList.setOrientation(LinearLayout.VERTICAL);
  pairsCard.addView(pairsList);
  search.addTextChangedListener(new android.text.TextWatcher(){
   public void beforeTextChanged(CharSequence text,int start,int count,int after){}
   public void onTextChanged(CharSequence text,int start,int before,int count){
    folderQuery=text.toString();
    filterPairs();
   }
   public void afterTextChanged(android.text.Editable text){}
  });
  syncsCol.addView(SahlTheme.secondary(this,getString(R.string.ui_5a32c28ea24e),()->startActivity(new Intent(this,LanActivity.class))));
  refreshPairs(search);

  // Tab 1: Accounts & Devices
  LinearLayout accountsCol=makeTabColumn();
  tabPages[1]=makeTabPage(accountsCol);
  pager.addView(tabPages[1]);

  LinearLayout connect=card(accountsCol,"Cloud accounts");
  status=SahlTheme.label(this,"",15,SahlTheme.MUTED);connect.addView(status);
  accountsList=new LinearLayout(this);accountsList.setOrientation(LinearLayout.VERTICAL);
  connect.addView(accountsList);
  connectButton=SahlTheme.button(this,getString(R.string.ui_9ec6ac9243ef),this::connect);connect.addView(connectButton);
  connectGoogleButton=SahlTheme.button(this,getString(R.string.ui_4a12c0a38a37),this::connectGoogle);connect.addView(connectGoogleButton);
  disconnectButton=SahlTheme.secondary(this,getString(R.string.ui_a0859ff9e113),this::disconnect);connect.addView(disconnectButton);

  LinearLayout lanCard=card(accountsCol,"Paired PCs (Wi-Fi)");
  lanSummary=SahlTheme.label(this,"",14,SahlTheme.MUTED);lanCard.addView(lanSummary);
  lanCard.addView(SahlTheme.secondary(this,getString(R.string.ui_f1944d416c84),()->startActivity(new Intent(this,LanActivity.class))));
  refreshAccountsTab();

  // Tab 2: History & Backups
  LinearLayout historyCol=makeTabColumn();
  tabPages[2]=makeTabPage(historyCol);
  pager.addView(tabPages[2]);

  LinearLayout phoneDataCard=card(historyCol,"Messages & apps");
  phoneDataCard.addView(SahlTheme.label(this,getString(R.string.ui_ab19ff45c168),14,SahlTheme.MUTED));
  phoneDataCard.addView(SahlTheme.secondary(this,getString(R.string.ui_ff8c768c4866),()->startActivity(new Intent(this,PhoneDataActivity.class))));

  LinearLayout log=card(historyCol,"History");
  history=SahlTheme.label(this,"",14,SahlTheme.MUTED);refreshHistory();
  log.addView(SahlTheme.secondary(this,getString(R.string.ui_ebbc55f9ce12),this::refreshHistory));
  log.addView(SahlTheme.secondary(this,getString(R.string.ui_77df1f43e95e),()->{
   ScrollView list=new ScrollView(this);
   list.addView(SahlTheme.label(this,historyText(50),15,SahlTheme.TEXT));
   Tr.builder(this).setTitle(getString(R.string.ui_a98a1c63047d)).setView(list).setPositiveButton(getString(R.string.ui_bbfa773e5a63),null).show();
  }));
  log.addView(history);

  // Tab 3: Settings
  LinearLayout settingsCol=makeTabColumn();
  tabPages[3]=makeTabPage(settingsCol);
  pager.addView(tabPages[3]);

  LinearLayout prefsCard=card(settingsCol,"Settings");
  settingsStatus=SahlTheme.label(this,"",14,SahlTheme.MUTED);prefsCard.addView(settingsStatus);
  prefsCard.addView(SahlTheme.secondary(this,getString(R.string.health_title),this::showBackgroundSetup));
  prefsCard.addView(SahlTheme.secondary(this,getString(R.string.config_export),()->startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json").putExtra(Intent.EXTRA_TITLE,SettingsBackup.FILE_NAME),71)));
  prefsCard.addView(SahlTheme.secondary(this,getString(R.string.config_import),()->startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json"),72)));
  prefsCard.addView(SahlTheme.secondary(this,"Language / اللغة",this::chooseLanguage));
  LinearLayout updateCard=card(settingsCol,"Version & updates");
  updateCard.addView(SahlTheme.label(this,"Installed version: v"+BuildConfig.VERSION_NAME,14,SahlTheme.MUTED));
  Button updates=SahlTheme.secondary(this,getString(R.string.ui_736b9062b336),()->{});
  updates.setOnClickListener(view->checkForUpdates(updates));
  updateCard.addView(updates);
  refreshSettingsStatus();

  LinearLayout unionCard=card(settingsCol,getString(R.string.union_title));
  HorizontalScrollView unionScroll=new HorizontalScrollView(this);
  unionScroll.setHorizontalScrollBarEnabled(false);
  unionRow=new LinearLayout(this);
  unionRow.setOrientation(LinearLayout.HORIZONTAL);
  unionScroll.addView(unionRow);
  unionCard.addView(unionScroll);
  refreshUnion();

  // Bottom tab bar
  tabBar=new LinearLayout(this);
  tabBar.setOrientation(LinearLayout.HORIZONTAL);
  tabBar.setBackgroundColor(SahlTheme.PANEL);
  int tp=SahlTheme.dp(this,6);
  tabBar.setPadding(tp,tp,tp,tp);
  tabBar.setElevation(SahlTheme.dp(this,6));
  root.addView(tabBar);

  content=root;
  setContentView(root);
  SahlTheme.applySafeInsets(root,true);
  SahlTheme.applySystemBarAppearance(this);
  selectTab(activeTab);
  Tr.tree(this,root);
 }

 private void refreshUnion(){
  if(unionRow==null)return;
  SahlUnion.render(this,unionRow);
 }

 private void selectTab(int index){
  activeTab=Math.max(0,Math.min(3,index));
  for(int i=0;i<tabPages.length;i++){
   if(tabPages[i]!=null)tabPages[i].setVisibility(i==activeTab?View.VISIBLE:View.GONE);
  }
  if(tabBar!=null){
   tabBar.removeAllViews();
   String[] titles={"Syncs","Accounts","History","Settings"};
   for(int i=0;i<titles.length;i++){
    final int target=i;
    tabBar.addView(SahlTheme.tabButton(this,titles[i],i==activeTab,()->selectTab(target)));
   }
  }
 }

 private final Map<View,String> searchablePairs=new LinkedHashMap<>();
 private TextView emptySearchLabel;
 private LinearLayout batteryBanner;
 private boolean batteryBannerDismissed;
 private Button syncAllCloudBtn;

 private void updateBatteryBanner(){
  if(batteryBanner==null)return;
  boolean hasAnyPair=false;
  try{
   if(Store.pairs(this).length()>0)hasAnyPair=true;
   else{
    for(LanPairs.Pair p:new LanPairs(getSharedPreferences("lan-sync",MODE_PRIVATE)).list())if(p.ready()){hasAnyPair=true;break;}
   }
  }catch(Exception ignored){}
  batteryBanner.setVisibility(!batteryBannerDismissed&&!backgroundAllowed()&&hasAnyPair?View.VISIBLE:View.GONE);
 }

 private void syncAllCloudPairs(){
  try{
   JSONArray all=Store.pairs(this);
   int started=0;
   for(int i=0;i<all.length();i++){
    JSONObject pair=all.getJSONObject(i);
    if(!pair.optBoolean("enabled",true)||!pairAccountConnected(pair))continue;
    BackupWorker.enqueue(this,pair,false);
    started++;
   }
   if(started==0)message(getString(R.string.sync_all_none_connected));
   else Toast.makeText(this,getString(R.string.sync_all_started,started),Toast.LENGTH_SHORT).show();
  }catch(Exception e){message(getString(R.string.ui_30ff1dd64a34));}
 }

 private String formatLastSync(long ts){
  if(ts<=0)return getString(R.string.last_sync_never);
  long diffMs=Math.max(0,System.currentTimeMillis()-ts);
  long mins=diffMs/60_000L;
  if(mins<1)return getString(R.string.last_sync_just_now);
  if(mins<60)return getString(R.string.last_sync_mins,mins);
  return getString(R.string.last_sync_at,java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,java.text.DateFormat.SHORT,Tr.locale(this)).format(new Date(ts)));
 }

 private void refreshPairs(EditText searchView){
  if(pairsList==null)return;
  ownerLabels.clear();
  searchablePairs.clear();
  for(Runnable remove:unwatch)remove.run();unwatch.clear();
  pairsList.removeAllViews();
  try{
   JSONArray all=Store.pairs(this);
   int enabledCount=0;
   for(int i=0;i<all.length();i++)if(all.getJSONObject(i).optBoolean("enabled",true))enabledCount++;
   if(syncAllCloudBtn!=null)syncAllCloudBtn.setVisibility(enabledCount>=2?View.VISIBLE:View.GONE);
   updateBatteryBanner();
   if(searchView!=null)searchView.setVisibility(all.length()>1?View.VISIBLE:View.GONE);
   if(all.length()==0){
    pairsList.addView(SahlTheme.label(this,getString(R.string.ui_a0f1b4470333),15,SahlTheme.MUTED));
    return;
   }
   for(int i=0;i<all.length();i++){
    JSONObject pair=all.getJSONObject(i);
    String id=pair.getString("id");
    String title=pair.getString("name");
    SyncProvider provider=SyncProvider.from(pair.optString("provider"));

    LinearLayout entry=new LinearLayout(this);
    entry.setOrientation(LinearLayout.VERTICAL);
    int inner=SahlTheme.dp(this,14);entry.setPadding(inner,inner,inner,inner);
    entry.setBackground(SahlTheme.rounded(this,android.graphics.Color.parseColor("#183029")));
    LinearLayout.LayoutParams gap=new LinearLayout.LayoutParams(-1,-2);gap.topMargin=SahlTheme.dp(this,10);entry.setLayoutParams(gap);
    pairsList.addView(entry);
    searchablePairs.put(entry,(title+" "+pair.optString("remoteName")+" "+provider.displayName).toLowerCase(Locale.ROOT));

    LinearLayout topRow=new LinearLayout(this);
    topRow.setOrientation(LinearLayout.HORIZONTAL);
    topRow.setGravity(Gravity.CENTER_VERTICAL);
    TextView titleView=SahlTheme.label(this,title,17,SahlTheme.TEXT);
    titleView.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1f));
    topRow.addView(titleView);
    TextView statusPill=SahlTheme.badge(this,Tr.t(this,"Ready"),android.graphics.Color.parseColor("#1E332C"),SahlTheme.MUTED);
    LinearLayout.LayoutParams pillLp=new LinearLayout.LayoutParams(-2,-2);pillLp.setMarginEnd(SahlTheme.dp(this,6));
    topRow.addView(statusPill,pillLp);
    int badgeBg=provider==SyncProvider.GOOGLE_DRIVE?android.graphics.Color.parseColor("#2A3D1F"):android.graphics.Color.parseColor("#1E3A4A");
    topRow.addView(SahlTheme.badge(this,provider.displayName,badgeBg,SahlTheme.TEXT));
    entry.addView(topRow);

    entry.addView(SahlTheme.label(this,directionLabel(pair)+" / "+pair.optString("remoteName")+"\n"+(pair.optBoolean("unmetered")?"Unmetered network":"Any network")+(pair.optBoolean("charging")?" / Charging":"")+(pair.optBoolean("daily")||pair.optInt("scheduleMode")!=0?" / Scheduled":" / Manual"),13,SahlTheme.MUTED));
    long lastTs=Store.lastPairSync(this,id);
    TextView lastSyncLabel=SahlTheme.label(this,formatLastSync(lastTs),12,SahlTheme.MUTED);
    entry.addView(lastSyncLabel);
    TextView owner=SahlTheme.label(this,"",13,SahlTheme.MUTED);
    entry.addView(owner);
    ownerLabels.put(owner,pair);
    updateOwnerLabel(owner,pair);

    TextView manual=SahlTheme.label(this,"",13,SahlTheme.MUTED),scheduled=SahlTheme.label(this,"",13,SahlTheme.MUTED);
    ProgressBar progressBar=SahlTheme.progressBar(this);
    entry.addView(manual);entry.addView(progressBar);entry.addView(scheduled);

    LinearLayout quickRow=new LinearLayout(this);
    quickRow.setOrientation(LinearLayout.HORIZONTAL);
    Button syncNow=SahlTheme.compactButton(this,getString(R.string.ui_2b7d938e6787),()->BackupWorker.enqueue(this,pair,false));
    LinearLayout.LayoutParams syncLp=new LinearLayout.LayoutParams(0,-2,1f);
    syncLp.rightMargin=SahlTheme.dp(this,6);
    syncNow.setLayoutParams(syncLp);
    Button stopBtn=SahlTheme.compactSecondary(this,getString(R.string.ui_9e253470c876),()->cancelBackup(pair));
    stopBtn.setEnabled(false);stopBtn.setAlpha(0.45f);
    LinearLayout.LayoutParams stopLp=new LinearLayout.LayoutParams(0,-2,1f);
    stopBtn.setLayoutParams(stopLp);
    quickRow.addView(syncNow);quickRow.addView(stopBtn);
    entry.addView(quickRow);

    LinearLayout actions=new LinearLayout(this);
    actions.setOrientation(LinearLayout.VERTICAL);
    actions.setVisibility(id.equals(openFolder)?View.VISIBLE:View.GONE);
    Button toggle=SahlTheme.compactSecondary(this,getString(R.string.ui_e895c5dcfa6e),()->{});
    toggle.setCompoundDrawablesRelativeWithIntrinsicBounds(0,0,id.equals(openFolder)?R.drawable.ic_expand_less:R.drawable.ic_expand_more,0);
    toggle.setOnClickListener(view->{
     boolean expanded=actions.getVisibility()!=View.VISIBLE;
     openFolder=expanded?id:null;
     actions.setVisibility(expanded?View.VISIBLE:View.GONE);
     toggle.setCompoundDrawablesRelativeWithIntrinsicBounds(0,0,expanded?R.drawable.ic_expand_less:R.drawable.ic_expand_more,0);
    });
    entry.addView(toggle);
    entry.addView(actions);

    String generation=pair.optString("scheduleGeneration");
    watchPairWork(id,generation,manual,scheduled,progressBar,statusPill,stopBtn,lastSyncLabel);
    actions.addView(SahlTheme.compactSecondary(this,getString(R.string.ui_c7f73bb54d92),()->editPair(pair)));
    actions.addView(SahlTheme.compactSecondary(this,getString(R.string.ui_81c0d915fa6d),()->showFolderHistory(pair)));
    actions.addView(SahlTheme.compactSecondary(this,getString(R.string.ui_91f86581f16b),()->showVersionFiles(pair)));
    Button remove=SahlTheme.compactSecondary(this,getString(R.string.ui_3bde7ed54b83),()->removePair(pair));
    remove.setTextColor(android.graphics.Color.parseColor("#E8857A"));actions.addView(remove);
   }
   emptySearchLabel=SahlTheme.label(this,getString(R.string.ui_ef9a5b324053),15,SahlTheme.MUTED);
   pairsList.addView(emptySearchLabel);
   filterPairs();
  }catch(Exception e){message("Could not load folder backups.");}
 }

 private void filterPairs(){
  if(searchablePairs.isEmpty())return;
  String query=folderQuery.trim().toLowerCase(Locale.ROOT);
  boolean any=false;
  for(Map.Entry<View,String> item:searchablePairs.entrySet()){
   boolean match=item.getValue().contains(query);
   item.getKey().setVisibility(match?View.VISIBLE:View.GONE);
   any|=match;
  }
  if(emptySearchLabel!=null)emptySearchLabel.setVisibility(any?View.GONE:View.VISIBLE);
 }

 private void refreshPcCard(){
  if(pcSummary==null||pcBadge==null||pcBar==null)return;
  PcStatus cached=PcStatusClient.cached(this);
  if(cached==null){
   pcSummary.setText(Tr.t(this,"No PC status yet"));
   pcBadge.setText(Tr.t(this,googleAccounts.isEmpty()?"Ready":"Refresh"));
   pcBar.setProgress(0);
   return;
  }
  int pct=cached.overallPercent();
  pcBar.setProgress(pct);
  String meta=cached.pcName+"  •  "+pct+"%  •  C: "+String.format(java.util.Locale.US,"%.1f GB",cached.diskFreeGb);
  pcSummary.setText(meta);
  if("syncing".equals(cached.overallState)){pcBadge.setText(Tr.t(this,"Syncing"));pcBadge.setTextColor(android.graphics.Color.parseColor("#60A5FA"));}
  else if("paused".equals(cached.overallState)){pcBadge.setText(Tr.t(this,"Paused"));pcBadge.setTextColor(android.graphics.Color.parseColor("#F59E0B"));}
  else if("error".equals(cached.overallState)){pcBadge.setText(Tr.t(this,"Attention"));pcBadge.setTextColor(android.graphics.Color.parseColor("#EF4444"));}
  else{pcBadge.setText(Tr.t(this,"Ready"));pcBadge.setTextColor(android.graphics.Color.parseColor("#2ECC71"));}
 }
 private void fetchPcStatusBackground(){
  if(googleAccounts.isEmpty()){startActivity(new Intent(this,PcMonitorActivity.class));return;}
  if(pcSummary!=null)pcSummary.setText(Tr.t(this,"Checking Google Drive…"));
  io.execute(()->{
   try{
    PcStatusClient.fetch(getApplicationContext());
    runOnUiThread(()->{if(!isDestroyed()&&!isFinishing())refreshPcCard();});
   }catch(Exception ignored){
    runOnUiThread(()->{if(!isDestroyed()&&!isFinishing())refreshPcCard();});
   }
  });
 }
 private void refreshAccountsTab(){
  updateAccountStatus();
  updateAccountButtons();
  if(accountsList!=null){
   accountsList.removeAllViews();
   for(CloudAccount acc:allCloudAccounts()){
    LinearLayout row=new LinearLayout(this);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    int p=SahlTheme.dp(this,10);row.setPadding(p,p,p,p);
    row.setBackground(SahlTheme.rounded(this,android.graphics.Color.parseColor("#183029")));
    LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=SahlTheme.dp(this,8);
    row.setLayoutParams(lp);
    TextView lbl=SahlTheme.label(this,"["+acc.provider.displayName+"] "+acc.label,14,SahlTheme.TEXT);
    lbl.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1f));
    row.addView(lbl);
    accountsList.addView(row);
   }
  }
  if(lanSummary!=null){
   try{
    List<LanPairs.Pair> pcs=new LanPairs(getSharedPreferences("lan-sync",MODE_PRIVATE)).list();
    int ready=0;
    for(LanPairs.Pair p:pcs)if(p.ready())ready++;
    lanSummary.setText(ready==0?Tr.t(this,getString(R.string.ui_dc65dc505f6c)):ready+" paired PC folder"+(ready==1?"":"s"));
   }catch(Exception ignored){lanSummary.setText("");}
  }
 }

 private void refreshSettingsStatus(){
  if(settingsStatus==null)return;
  String lang=Tr.language(this);
  String langLabel="ar".equals(lang)?"العربية":"en".equals(lang)?"English":"Auto";
  String bg=backgroundAllowed()?"Allowed":"Restricted";
  settingsStatus.setText(Tr.t(this,getString(R.string.ui_89b86ab0e66f))+": "+langLabel+"  ·  "+Tr.t(this,getString(R.string.ui_c9c6300e3f3f))+": "+bg);
 }

 private void watchPairWork(String id,String generation,TextView manual,TextView scheduled,
   ProgressBar bar,TextView statusPill,Button stopBtn,TextView lastSyncLabel){
  WorkManager wm=WorkManager.getInstance(this);
  boolean timed=!generation.isEmpty();
  androidx.lifecycle.LiveData<List<WorkInfo>> manualLive=wm.getWorkInfosForUniqueWorkLiveData("manual-"+id);
  androidx.lifecycle.LiveData<List<WorkInfo>> schedLive=timed?wm.getWorkInfosByTagLiveData(generation):wm.getWorkInfosForUniqueWorkLiveData("scheduled-"+id);
  androidx.lifecycle.LiveData<List<WorkInfo>> changeLive=wm.getWorkInfosByTagLiveData(FolderChangeWork.tag(id,false));
  androidx.lifecycle.LiveData<List<WorkInfo>> retryLive=wm.getWorkInfosByTagLiveData(BackupWorker.retryTag(id));

  @SuppressWarnings("unchecked")
  List<WorkInfo>[] buckets=new List[4];
  Runnable render=()->{
   if(isDestroyed())return;
   List<WorkInfo> combinedActive=new ArrayList<>();
   for(List<WorkInfo> b:buckets)if(b!=null)combinedActive.addAll(b);

   WorkInfo running=null,enqueued=null,latestManual=null,latestSched=null;
   if(buckets[0]!=null&&!buckets[0].isEmpty())latestManual=pickPrimary(buckets[0],false);
   if(buckets[1]!=null&&!buckets[1].isEmpty())latestSched=pickPrimary(buckets[1],timed);
   for(WorkInfo w:combinedActive){
    if(w.getState()==WorkInfo.State.RUNNING){running=w;break;}
    if(w.getState()==WorkInfo.State.ENQUEUED&&enqueued==null)enqueued=w;
   }

   boolean isBusy=running!=null||enqueued!=null;
   stopBtn.setEnabled(isBusy);
   stopBtn.setAlpha(isBusy?1f:0.45f);

   if(running!=null){
    applyRunningProgress(running,manual,bar);
    statusPill.setText(Tr.t(this,"Syncing"));
    statusPill.setBackground(SahlTheme.rounded(this,android.graphics.Color.parseColor("#33280B")));
    statusPill.setTextColor(SahlTheme.GOLD);
   }else{
    bar.setVisibility(View.GONE);
    if(latestManual==null)manual.setText(Tr.t(this,"Manual: ready"));
    else applyFinishedOrQueued("Manual: ",latestManual,manual,false);
    if(enqueued!=null){
     statusPill.setText(Tr.t(this,"Queued"));
     statusPill.setBackground(SahlTheme.rounded(this,android.graphics.Color.parseColor("#2A2411")));
     statusPill.setTextColor(android.graphics.Color.parseColor("#F59E0B"));
    }else if((latestManual!=null&&latestManual.getState()==WorkInfo.State.FAILED)
     ||(latestSched!=null&&latestSched.getState()==WorkInfo.State.FAILED)){
     statusPill.setText(Tr.t(this,"Attention"));
     statusPill.setBackground(SahlTheme.rounded(this,android.graphics.Color.parseColor("#3B1518")));
     statusPill.setTextColor(android.graphics.Color.parseColor("#FF9B93"));
    }else if((latestManual!=null&&latestManual.getState()==WorkInfo.State.SUCCEEDED)
     ||(latestSched!=null&&latestSched.getState()==WorkInfo.State.SUCCEEDED)){
     statusPill.setText(Tr.t(this,"Synced"));
     statusPill.setBackground(SahlTheme.rounded(this,android.graphics.Color.parseColor("#0F2E22")));
     statusPill.setTextColor(android.graphics.Color.parseColor("#80E5C8"));
     lastSyncLabel.setText(formatLastSync(Store.lastPairSync(this,id)));
    }else{
     statusPill.setText(Tr.t(this,"Ready"));
     statusPill.setBackground(SahlTheme.rounded(this,android.graphics.Color.parseColor("#1E332C")));
     statusPill.setTextColor(SahlTheme.MUTED);
    }
   }
   if(latestSched==null)scheduled.setText(Tr.t(this,"Schedule: off"));
   else applyFinishedOrQueued(timed?"Schedule: ":"Daily: ",latestSched,scheduled,timed);
  };

  List<androidx.lifecycle.LiveData<List<WorkInfo>>> sources=Arrays.asList(manualLive,schedLive,changeLive,retryLive);
  for(int i=0;i<sources.size();i++){
   final int idx=i;
   androidx.lifecycle.LiveData<List<WorkInfo>> src=sources.get(idx);
   androidx.lifecycle.Observer<List<WorkInfo>> obs=rows->{buckets[idx]=rows;render.run();};
   src.observeForever(obs);
   unwatch.add(()->src.removeObserver(obs));
  }
 }

 private static WorkInfo pickPrimary(List<WorkInfo> rows,boolean timed){
  WorkInfo selected=rows.get(0);
  for(WorkInfo row:rows)if(!row.getState().isFinished()){selected=row;if(row.getState()==WorkInfo.State.RUNNING)break;}
  if(timed&&selected.getState()!=WorkInfo.State.RUNNING){
   for(WorkInfo row:rows)if(row.getState()==WorkInfo.State.ENQUEUED
    &&(selected.getState()!=WorkInfo.State.ENQUEUED||row.getNextScheduleTimeMillis()<selected.getNextScheduleTimeMillis()))selected=row;
  }
  return selected;
 }

 private void applyRunningProgress(WorkInfo selected,TextView label,ProgressBar bar){
  Data progress=selected.getProgress();
  String stage=Objects.toString(progress.getString("stage"),"");
  String file=Objects.toString(progress.getString("file"),"Preparing backup");
  int slash=Math.max(file.lastIndexOf('/'),file.lastIndexOf('\\'));
  String baseName=slash>=0&&slash<file.length()-1?file.substring(slash+1):file;
  long total=progress.getLong("totalBytes",0);
  long speed=progress.getLong("bytesPerSec",0);
  String transfer="";
  if(total>0){
   long accepted=progress.getLong("acceptedBytes",0);
   int pct=(int)(accepted*100/total);
   bar.setVisibility(View.VISIBLE);bar.setIndeterminate(false);bar.setProgress(pct);
   String verb=progress.getBoolean("resumed",false)?"Resumed upload":"Uploading";
   String speedText=speed>0?String.format(Tr.locale(this)," · %.2f MiB/s",speed/1048576.0):"";
   transfer=String.format(Tr.locale(this),"\n%s: %.1f / %.1f MiB (%d%%)%s",
    verb,accepted/1048576.0,total/1048576.0,pct,speedText);
  }else{
   bar.setVisibility(View.VISIBLE);bar.setIndeterminate(true);
  }
  int uploaded=progress.getInt("uploaded",0),downloaded=progress.getInt("downloaded",0);
  String totals=progress.hasKeyWithValueOfType("filesChecked",Integer.class)
   ?"Files checked so far: "+progress.getInt("filesChecked",0)+" / Synced: "+(uploaded+downloaded)+"\n":"";
  String stagePrefix=stage.isEmpty()?"Running - ":stage+" - ";
  label.setText(stagePrefix+baseName+transfer+"\n"+totals+uploaded+" uploaded, "+downloaded
   +" downloaded, "+progress.getInt("unchanged",0)+" unchanged, "+progress.getInt("conflicts",0)+" conflicts");
 }

 private void applyFinishedOrQueued(String prefix,WorkInfo selected,TextView label,boolean timed){
  switch(selected.getState()){
   case RUNNING: label.setText(Tr.t(this,prefix+"Running"));break;
   case ENQUEUED: label.setText(Tr.t(this,prefix+(timed?(selected.getNextScheduleTimeMillis()>System.currentTimeMillis()
     ?"Next: "+java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.DEFAULT,java.text.DateFormat.DEFAULT,Tr.locale(this)).format(new Date(selected.getNextScheduleTimeMillis()))
     :"Due / waiting for Android and selected conditions"):"Queued / waiting for network, battery or another backup")+(selected.getRunAttemptCount()>0?" - retry pending":"")));break;
   case SUCCEEDED: label.setText(Tr.t(this,prefix+Objects.toString(selected.getOutputData().getString("summary"),"Done")));break;
   case FAILED: label.setText(Tr.t(this,prefix+Objects.toString(selected.getOutputData().getString("summary"),
    "Failed or conflicts - see Backup activity; tap Back up now / Retry")));break;
   case CANCELLED: label.setText(Tr.t(this,prefix+"Cancelled / off. An accepted cloud request may still finish."));break;
   default: label.setText(Tr.t(this,prefix+"Waiting"));
  }
 }

 private void cancelBackup(JSONObject pair){
  String id=pair.optString("id");
  boolean hasSchedule=pair.optBoolean("daily")||pair.optInt("scheduleMode")!=0||!pair.optString("scheduleGeneration").isEmpty();
  SahlTheme.DialogBuilder dialog=Tr.builder(this)
   .setTitle(getString(R.string.ui_11cf2a717add))
   .setMessage(getString(R.string.stop_backup_message))
   .setNegativeButton(getString(R.string.ui_fecf6907102b),null)
   .setPositiveButton(getString(R.string.stop_now_keep_schedule),(d,w)->{
    try{
     WorkManager wm=WorkManager.getInstance(this);
     wm.cancelUniqueWork("manual-"+id);
     wm.cancelAllWorkByTag(FolderChangeWork.tag(id,false));
     wm.cancelAllWorkByTag(BackupWorker.retryTag(id));
     Store.history(this,id,pair.optString("name")+": stopped manually; schedule kept.");
     draw();loadAccount();
    }catch(Exception e){message("Could not cancel backup. Try again.");}
   });
  if(hasSchedule){
   dialog.setNeutralButton(getString(R.string.stop_and_disable_schedule),(d,w)->{
    try{
     JSONObject saved=Store.pair(this,id);
     synchronized(BackupSchedule.class){
      saved.put("daily",false).put("scheduleMode",0).put("scheduleGeneration","");
      Store.update(this,saved);BackupSchedule.cancel(this,id);
     }
     WorkManager wm=WorkManager.getInstance(this);
     wm.cancelUniqueWork("manual-"+id);
     wm.cancelAllWorkByTag(FolderChangeWork.tag(id,false));
     wm.cancelAllWorkByTag(BackupWorker.retryTag(id));
     Store.history(this,id,pair.optString("name")+": cancellation requested; schedule turned off. Completed uploads and history kept.");
     draw();loadAccount();
    }catch(Exception e){message("Could not cancel backup. Try again.");}
   });
  }
  dialog.show();
 }
 private void editPair(JSONObject original){
  try{
   JSONObject pair=Store.pair(this,original.getString("id"));
   LinearLayout form=new LinearLayout(this);form.setOrientation(LinearLayout.VERTICAL);int pad=SahlTheme.dp(this,20);form.setPadding(pad,pad,pad,pad);
   form.addView(SahlTheme.label(this,getString(R.string.ui_7b425c0952c0),14,SahlTheme.MUTED));
   EditText name=new EditText(this);name.setSingleLine(true);name.setHint(getString(R.string.ui_e1af20e3bf1d));name.setText(pair.getString("name"));form.addView(name);
   EditText exclude=new EditText(this);exclude.setHint(getString(R.string.ui_5927b3b0f9cc));exclude.setText(pair.optString("exclude"));form.addView(exclude);
   CheckBox wifi=new CheckBox(this);wifi.setText(getString(R.string.ui_7c8d374ba569));wifi.setChecked(pair.optBoolean("unmetered",true));form.addView(wifi);
   CheckBox charging=new CheckBox(this);charging.setText(getString(R.string.ui_66af28c6d10d));charging.setChecked(pair.optBoolean("charging"));form.addView(charging);
   form.addView(SahlTheme.label(this,getString(R.string.ui_19adc47be34b),16,SahlTheme.TEXT));
   final SahlTheme.SahlDialog[] holder=new SahlTheme.SahlDialog[1];
   form.addView(SahlTheme.secondary(this,getString(R.string.ui_6db9f50dce43),()->{
    editingPair=original.optString("id");if(holder[0]!=null)holder[0].dismiss();
    pickPhoneFolder(45,Uri.parse(pair.optString("local")));
   }));
   String remoteProvider=SyncProvider.from(pair.optString("provider")).displayName;
   form.addView(SahlTheme.secondary(this,"Change "+remoteProvider+" folder ("+pair.optString("remoteName")+")",()->{
    editingPair=original.optString("id");if(holder[0]!=null)holder[0].dismiss();
    selectCloudAccount("Choose a cloud account",true,owner->chooseCloudRemote(owner,"root",owner.provider.displayName));
   }));
   Spinner direction=addDirection(form,pair.optString("direction","upload"));
   CheckBox deletions=new CheckBox(this);deletions.setText(getString(R.string.ui_ceb8c2f8d93a));
   deletions.setChecked(pair.optBoolean("syncDeletions",true));form.addView(deletions);
   form.addView(SahlTheme.label(this,getString(R.string.ui_41d62f419ec7),15,SahlTheme.TEXT));
   Spinner keep=new Spinner(this);
   int[] keepValues={3,10,30,100,0};
   keep.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,Tr.all(this,new String[]{"3","10","30","100","All (no cleanup)"})));
   for(int k=0;k<keepValues.length;k++)if(keepValues[k]==pair.optInt("keepVersions",10))keep.setSelection(k);
   form.addView(keep);
   CheckBox notify=new CheckBox(this);notify.setText(getString(R.string.ui_39ed2cea8714));
   notify.setChecked(pair.optBoolean("notify",true));form.addView(notify);
   ScheduleEditor schedule=new ScheduleEditor(this,form,pair);
   ScrollView scroll=new ScrollView(this);scroll.addView(form);
   SahlTheme.SahlDialog dialog=Tr.builder(this).setTitle(getString(R.string.ui_75fae892c5f7)).setView(scroll).setNegativeButton(getString(R.string.ui_77dfd2135f4d),null).setPositiveButton(getString(R.string.ui_efc007a393f6),null).create();
   holder[0]=dialog;
   dialog.setOnShowListener(ignored->dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
    try{String title=name.getText().toString().trim();if(title.isEmpty()){name.setError("Enter a backup name");return;}
     if(!applyDirection(pair,direction))return;
     pair.put("name",title).put("exclude",exclude.getText().toString()).put("unmetered",wifi.isChecked()).put("charging",charging.isChecked())
      .put("syncDeletions",deletions.isChecked()).put("keepVersions",keepValues[keep.getSelectedItemPosition()]).put("notify",notify.isChecked());
     long due=schedule.apply(pair);
     synchronized(BackupSchedule.class){
      Store.update(this,pair);BackupSchedule.cancel(this,pair.getString("id"));
      if(due>0)BackupSchedule.enqueue(this,pair,due);
     }

     dialog.dismiss();draw();loadAccount();if(due>0)offerBackgroundSetup();
    }catch(IllegalArgumentException e){message(e.getMessage());}catch(Exception e){message("Could not save backup settings.");}
   }));dialog.show();
  }catch(Exception e){message("Could not load backup settings.");}
 }
 private void showFolderHistory(JSONObject pair){
  ScrollView list=new ScrollView(this);
  String entries=historyText("history-"+pair.optString("id"),50);
  list.addView(SahlTheme.label(this,entries,15,SahlTheme.TEXT));
  Tr.builder(this).setTitle(pair.optString("name")+" - Backup activity")
   .setView(list).setPositiveButton(getString(R.string.ui_bbfa773e5a63),null).show();
 }
 private void refreshHistory(){history.setText(historyText(3));}
 private String historyText(int limit){return historyText("history",limit);}
 private String historyText(String key,int limit){
  try{String pairId="history".equals(key)?null:key.substring("history-".length());JSONArray all=Store.historyList(this,pairId,limit);StringBuilder text=new StringBuilder();for(int i=0;i<all.length();i++){JSONObject row=all.getJSONObject(i);text.append(java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.DEFAULT,java.text.DateFormat.DEFAULT,Tr.locale(this)).format(new Date(row.getLong("time")))).append('\n').append(row.getString("message")).append("\n\n");}return text.length()==0?"No backup runs yet.":text.toString();}
  catch(Exception e){return "History is unavailable.";}
 }
 private void updateAccountButtons(){
  connectButton.setEnabled(auth!=null);
  connectButton.setText(!Auth.configured()?"OneDrive setup required":auth==null?"Preparing OneDrive...":"Add Microsoft account");
  connectGoogleButton.setEnabled(GoogleAuth.configured());
  connectGoogleButton.setText(GoogleAuth.configured()?"Add Google Drive account":"Google Drive setup required");
  disconnectButton.setEnabled(!accounts.isEmpty()||!googleAccounts.isEmpty());
  for(Map.Entry<TextView,JSONObject> entry:ownerLabels.entrySet())updateOwnerLabel(entry.getKey(),entry.getValue());
 }

 private boolean pairAccountConnected(JSONObject pair){
  String id=pair.optString("account");
  if(SyncProvider.from(pair.optString("provider"))==SyncProvider.GOOGLE_DRIVE)
   return GoogleAuth.account(this,id)!=null;
  return connectedAccount(id)!=null;
 }

 private void updateOwnerLabel(TextView label,JSONObject pair){
  SyncProvider provider=SyncProvider.from(pair.optString("provider"));
  if(provider==SyncProvider.GOOGLE_DRIVE){
   GoogleAuth.Account owner=GoogleAuth.account(this,pair.optString("account"));
   label.setText(owner==null?"Account: "+pair.optString("accountLabel","Google account")+" (connect to access)"
    :"Account: "+owner.email);
   return;
  }
  IAccount owner=connectedAccount(pair.optString("account"));
  label.setText(owner==null?"Account: "+pair.optString("accountLabel","Microsoft account")+" (connect to access)"
   :"Account: "+accountLabel(owner));
 }

 private void connect(){
  if(auth==null)return;
  AuthenticationCallback callback=new AuthenticationCallback(){
   public void onSuccess(IAuthenticationResult result){loadAccount();}
   public void onError(MsalException error){message("Microsoft sign-in did not complete. Try adding the account again.");}
   public void onCancel(){}
  };
  auth.acquireToken(new AcquireTokenParameters.Builder().startAuthorizationFromActivity(this)
   .withScopes(Arrays.asList(Auth.SCOPES)).withPrompt(Prompt.SELECT_ACCOUNT).withCallback(callback).build());
 }

 private void connectGoogle(){
  try{
   GoogleAuth.beginSignIn(this,new GoogleAuth.SignInCallback(){
    @Override public void onSuccess(GoogleAuth.Account account){
     runOnUiThread(()->{
      if(isDestroyed()||isFinishing())return;
      googleAccounts=GoogleAuth.accounts(MainActivity.this);
      refreshAccountsTab();
      refreshPcCard();
     });
    }
    @Override public void onError(String msg){
     runOnUiThread(()->message(msg));
    }
   });
  }catch(Exception e){
   message(e.getMessage()!=null?e.getMessage():"Could not start Google sign-in.");
  }
 }

 private void disconnect(){
  selectCloudAccount("Disconnect which account?",false,owner->Tr.builder(this)
   .setTitle("Disconnect "+owner.provider.displayName+" account?")
   .setMessage("Disconnect "+owner.label+"? Backups for this account will require reconnecting it. Your folder settings stay saved.")
   .setNegativeButton(getString(R.string.ui_77dfd2135f4d),null).setPositiveButton(getString(R.string.ui_ed28e0686e12),(dialog,button)->io.execute(()->{
    try{
     synchronized(BackupWorker.class){
      if(owner.provider==SyncProvider.GOOGLE_DRIVE){
       GoogleAuth.removeAccount(this,owner.id);
      }else{
       if(auth==null||!auth.removeAccount(owner.msal))throw new java.io.IOException("Account was not removed");
      }
     }
     runOnUiThread(this::loadAccount);
    }catch(Exception error){runOnUiThread(()->message("Could not disconnect this account. Try again."));}
   })).show());
 }
 @Override protected void onActivityResult(int request,int result,Intent data){
  super.onActivityResult(request,result,data);
  if(request==71||request==72){if(result==RESULT_OK&&data!=null&&data.getData()!=null)configDocument(request,data.getData());return;}
  if(request==46){
   String id=healthLanPair;healthLanPair=null;
   if(result==RESULT_OK&&data!=null&&data.getData()!=null&&id!=null)try{
    takeFolderGrant(data);LanPairs pairs=LanPairs.open(this);LanPairs.Pair pair=pairs.get(id);
    if(pair!=null){pair.remap(data.getData().toString(),key->Store.forgetLanState(this,key));pairs.update(pair);}
   }catch(Exception error){message(getString(R.string.health_unavailable));}
   refreshHealth();return;
  }
  if(request==43){saveSnapshotCopy(result,data);return;}
  if(request==44){completeWriteGrant(result,data);return;}
  if(request==45){
   String id=editingPair;editingPair=null;
   if(result!=RESULT_OK||data==null||data.getData()==null||id==null)return;
   try{
    takeFolderGrant(data);
    JSONObject pair=Store.pair(this,id);
    boolean writes=SyncDirection.from(pair.optString("direction"))!=SyncDirection.UPLOAD;
    if(!FolderChangedReceiver.hasGrant(getContentResolver(),data.getData().toString(),writes)){
     message(writes?"Allow write access when choosing the folder.":"Allow read access when choosing the folder.");
     return;
    }
    changeFolders(pair.put("local",data.getData().toString()),"Phone folder changed");
   }catch(Exception e){message("Could not change the phone folder.");}
   return;
  }
  if(request==42&&result==RESULT_OK&&data!=null&&data.getData()!=null){
   Uri uri=data.getData();try{takeFolderGrant(data);pendingLocal=uri.toString();selectCloudAccount("Choose a cloud account",true,owner->chooseCloudRemote(owner,"root",owner.provider.displayName));}catch(Exception e){message("Persistent folder access was not granted.");}
  }
 }
 private void pickPhoneFolder(int request,Uri initial){
  Intent pick=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
   .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
  if(initial!=null)pick.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI,initial);
  startActivityForResult(pick,request);
 }

 private void takeFolderGrant(Intent data){
  int flags=data.getFlags();
  if((flags&Intent.FLAG_GRANT_READ_URI_PERMISSION)==0)
   throw new SecurityException("Phone folder read permission was not granted");
  if((flags&Intent.FLAG_GRANT_WRITE_URI_PERMISSION)!=0){
   getContentResolver().takePersistableUriPermission(data.getData(),
    Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
  }else{
   getContentResolver().takePersistableUriPermission(data.getData(),Intent.FLAG_GRANT_READ_URI_PERMISSION);
  }
 }

 private void completeWriteGrant(int result,Intent data){
  String tree=pendingWriteTree;
  pendingWriteTree=null;
  if(result!=RESULT_OK||data==null||data.getData()==null||tree==null)return;
  try{
   Uri original=Uri.parse(tree);
   if(!original.equals(data.getData())){message("Select the original phone folder to keep this backup pair.");return;}
   takeFolderGrant(data);
   if(FolderSync.writable(getContentResolver(),original))message("Write access granted. Save the sync mode in backup settings.");
   else message("Android did not grant write access to this folder.");
  }catch(Exception error){message("Could not grant write access to this folder.");}
 }

 private Spinner addDirection(LinearLayout form,String saved){
  form.addView(SahlTheme.label(this,getString(R.string.ui_0868d1c513f8),16,SahlTheme.TEXT));
  Spinner picker=new Spinner(this);
  picker.setContentDescription("Sync mode");
  ArrayAdapter<String> options=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item,
   Tr.all(this,new String[]{"Upload only (phone to cloud)","Download only (cloud to phone)","Two-way (newest modified wins)"}));
  options.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
  picker.setAdapter(options);
  picker.setSelection("newest".equals(saved)?2:"download".equals(saved)?1:0);
  form.addView(picker);
  return picker;
 }

 private String directionLabel(JSONObject pair){
  String cloud=SyncProvider.from(pair.optString("provider")).displayName;
  switch(SyncDirection.from(pair.optString("direction"))){
   case DOWNLOAD:return cloud+" to phone";
   case NEWEST:return "Two-way (newest wins)";
   default:return "Phone to "+cloud;
  }
 }

 private boolean applyDirection(JSONObject pair,Spinner direction)throws Exception{
  int selected=direction.getSelectedItemPosition();
  Uri tree=Uri.parse(pair.getString("local"));
  if(selected!=0&&!FolderSync.writable(getContentResolver(),tree)){
   Tr.builder(this).setTitle("Allow writing to the phone folder?")
    .setMessage("Select the same phone folder to allow Sahl Sync to save files from the cloud.")
    .setNegativeButton(getString(R.string.ui_77dfd2135f4d),null).setPositiveButton("Select folder",(dialog,button)->{
     pendingWriteTree=tree.toString();
     pickPhoneFolder(44,tree);
    }).show();
   return false;
  }
  pair.put("direction",selected==2?"newest":selected==1?"download":"upload");
  return true;
 }

 private void chooseCloudRemote(CloudAccount owner,String id,String name){
  if(owner.provider==SyncProvider.GOOGLE_DRIVE)chooseGoogleRemote(owner,id,name);
  else chooseRemote(id,name,owner.msal);
 }

 private void chooseGoogleRemote(CloudAccount owner,String id,String name){
  status.setText(getString(R.string.ui_42367e75c2db));
  io.execute(()->{
   try{
    GoogleDriveDrive gd=new GoogleDriveDrive(this,owner.id,null,null);
    CloudDrive.RemoteItem parent="root".equals(id)?gd.rootFolder():new CloudDrive.RemoteItem(id,name,true,0,0,"","","",true,null);
    List<CloudDrive.RemoteItem> folders=new ArrayList<>();
    for(CloudDrive.RemoteItem item:gd.children(parent.id))if(item.folder)folders.add(item);
    List<String> options=new ArrayList<>();
    options.add("Use this folder");
    options.add("Back to Google Drive root");
    for(CloudDrive.RemoteItem f:folders)options.add(f.name);
    runOnUiThread(()->{
     loadAccount();
     Tr.builder(this).setTitle(name).setItems(options.toArray(new String[0]),(d,index)->{
      try{
       if(index==0&&editingPair!=null)changeRemote(SyncProvider.GOOGLE_DRIVE,parent.id,name,owner.id,owner.label);
       else if(index==0)configurePair(SyncProvider.GOOGLE_DRIVE,parent.id,name,owner.id,owner.label);
       else if(index==1)chooseGoogleRemote(owner,"root","Google Drive");
       else{
        CloudDrive.RemoteItem folder=folders.get(index-2);
        chooseGoogleRemote(owner,folder.id,folder.name);
       }
      }catch(Exception e){message("Could not select folder.");}
     }).setNegativeButton(getString(R.string.ui_77dfd2135f4d),null).show();
    });
   }catch(Exception e){runOnUiThread(()->{loadAccount();message("Could not load Google Drive folders. Check connection and account permission.");});}
  });
 }

 private void chooseRemote(String id,String name,IAccount owner){
  if(auth==null)return;status.setText(getString(R.string.ui_4023d7b50912));
  io.execute(()->{
   try{
    Graph graph=Auth.graph(auth,owner.getId());
    JSONObject parent=graph.json("GET","/me/drive/"+(id.equals("root")?"root":"items/"+Uri.encode(id)),null);
    JSONArray folders=graph.folders(parent.getString("id"));
    List<String> options=new ArrayList<>();options.add("Use this folder");options.add("Back to OneDrive root");for(int i=0;i<folders.length();i++)options.add(folders.getJSONObject(i).getString("name"));
    runOnUiThread(()->{loadAccount();Tr.builder(this).setTitle(name).setItems(options.toArray(new String[0]),(d,index)->{try{if(index==0&&editingPair!=null)changeRemote(SyncProvider.ONEDRIVE,parent.getString("id"),name,owner.getId(),accountLabel(owner));else if(index==0)configurePair(SyncProvider.ONEDRIVE,parent.getString("id"),name,owner.getId(),accountLabel(owner));else if(index==1)chooseRemote("root","OneDrive",owner);else{JSONObject folder=folders.getJSONObject(index-2);chooseRemote(folder.getString("id"),folder.getString("name"),owner);}}catch(Exception e){message("Could not select folder.");}}).setNegativeButton(getString(R.string.ui_77dfd2135f4d),null).show();});
   }catch(Exception e){runOnUiThread(()->{loadAccount();message("Could not load OneDrive folders. Check connection and account permission.");});}
  });
 }
 private String editingPair;
 private void changeRemote(SyncProvider provider,String remote,String remoteName,String accountId,String accountLabel)throws Exception{
  String id=editingPair;editingPair=null;
  JSONObject pair=Store.pair(this,id).put("provider",provider.id).put("remote",remote).put("remoteName",remoteName)
   .put("account",accountId).put("accountLabel",accountLabel);
  changeFolders(pair,provider.displayName+" folder changed to "+remoteName);
 }
 /** Saves new folders and resets sync records, so the next run compares both folders fresh and deletes nothing. */
 private void changeFolders(JSONObject pair,String note)throws Exception{
  String id=pair.getString("id");
  io.execute(()->{
   try{
    BackupWorker.cancelPairWork(this,id);
    synchronized(BackupWorker.class){
     synchronized(BackupSchedule.class){
      synchronized(FolderChangeWork.class){
       // Catch work queued while cancellation was draining the old mapping.
       BackupWorker.cancelPairWork(this,id);
       JSONObject updated=Store.pair(this,id);
       for(String field:new String[]{"local","provider","remote","remoteName","account","accountLabel"})
        if(pair.has(field))updated.put(field,pair.get(field));
       if(!updated.optString("scheduleGeneration").isEmpty())
        updated.put("scheduleGeneration",UUID.randomUUID().toString());
       if(updated.optBoolean("needsRebinding")&&!updated.optString("local").isEmpty()&&!updated.optString("account").isEmpty())updated.put("enabled",true).put("needsRebinding",false);
       Store.remap(this,updated);
       FolderChangeWork.reset(this,id,false);
       BackupSchedule.restore(this,updated);
      }
     }
    }
    Store.history(this,id,note+". The next sync compares both folders fresh; nothing is deleted on that run.");
    runOnUiThread(()->{if(!isDestroyed()){message(note+". Tap Back up now to sync.");draw();loadAccount();}});
   }catch(Exception error){runOnUiThread(()->{if(!isDestroyed())message("Could not change the backup folders.");});}
  });
 }
 private void configurePair(SyncProvider provider,String remote,String remoteName,String accountId,String accountLabel){
  LinearLayout form=new LinearLayout(this);form.setOrientation(LinearLayout.VERTICAL);int pad=SahlTheme.dp(this,20);form.setPadding(pad,pad,pad,pad);
  EditText name=new EditText(this);name.setHint(getString(R.string.ui_e1af20e3bf1d));name.setSingleLine(true);form.addView(name);
  EditText exclude=new EditText(this);exclude.setHint(getString(R.string.ui_462ff9c735e9));form.addView(exclude);
  CheckBox wifi=new CheckBox(this);wifi.setText(getString(R.string.ui_7c8d374ba569));wifi.setChecked(true);form.addView(wifi);
  CheckBox charging=new CheckBox(this);charging.setText(getString(R.string.ui_66af28c6d10d));form.addView(charging);
  Spinner direction=addDirection(form,"upload");
  ScheduleEditor schedule=new ScheduleEditor(this,form,new JSONObject());
  ScrollView scroll=new ScrollView(this);scroll.addView(form);
  SahlTheme.SahlDialog dialog=Tr.builder(this).setTitle(getString(R.string.ui_867f2da59748)).setView(scroll).setNegativeButton(getString(R.string.ui_77dfd2135f4d),null).setPositiveButton(getString(R.string.ui_efc007a393f6),null).create();
  dialog.setOnShowListener(ignored->dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
   try{String title=name.getText().toString().trim();if(title.isEmpty()){name.setError("Enter a backup name");return;}
    JSONObject pair=new JSONObject().put("id",UUID.randomUUID().toString()).put("name",title).put("provider",provider.id).put("local",pendingLocal).put("remote",remote).put("remoteName",remoteName).put("account",accountId).put("accountLabel",accountLabel).put("exclude",exclude.getText().toString()).put("unmetered",wifi.isChecked()).put("charging",charging.isChecked());
    if(!applyDirection(pair,direction))return;
    long due=schedule.apply(pair);
    synchronized(BackupSchedule.class){Store.add(this,pair);if(due>0)BackupSchedule.enqueue(this,pair,due);}dialog.dismiss();draw();loadAccount();if(due>0)offerBackgroundSetup();
   }catch(IllegalArgumentException e){message(e.getMessage());}catch(Exception e){message("Could not save folder backup.");}
  }));dialog.show();
 }
 private CloudDrive driveForPair(JSONObject pair)throws Exception{
  SyncPair syncPair=SyncPair.fromJson(pair);
  if(syncPair.provider==SyncProvider.GOOGLE_DRIVE)return new GoogleDriveDrive(this,syncPair.account,syncPair.id,null);
  if(auth==null)throw new java.io.IOException("Sign-in unavailable");
  return new OneDriveDrive(Auth.graph(auth,syncPair.account));
 }
 private void showVersionFiles(JSONObject pair){
  if(!pairAccountConnected(pair)){message("Connect the cloud account for this folder first.");return;}
  try{
   JSONArray files=Store.files(this,pair.getString("id"));
   if(files.length()==0){message("Run this backup first. Version history stores the previous contents when a backed-up file changes.");return;}
   String[] names=new String[files.length()];for(int i=0;i<names.length;i++)names[i]=files.getJSONObject(i).getString("path");
   Tr.builder(this).setTitle(getString(R.string.ui_78ac549cfba1)).setItems(names,(d,index)->{try{showVersions(pair,files.getJSONObject(index));}catch(Exception e){message("Could not read file history.");}}).setNegativeButton(getString(R.string.ui_bbfa773e5a63),null).show();
  }catch(Exception e){message("Could not read file history.");}
 }
 private void showVersions(JSONObject pair,JSONObject file){
  io.execute(()->{
   try{
    List<CloudDrive.RemoteItem> versions=CloudBackup.versions(driveForPair(pair),SyncPair.fromJson(pair),file.getString("path"));
    runOnUiThread(()->{
     if(isFinishing()||isDestroyed())return;
     if(versions.isEmpty()){message("No older copies yet. On the next change, Sahl Sync archives the current file before updating it. Old hash-named alpha copies are unchanged.");return;}
     try{
      String[] labels=new String[versions.size()];
      for(int i=0;i<labels.length;i++){CloudDrive.RemoteItem version=versions.get(i);String filename=version.name;long date=Long.parseLong(filename.substring(0,filename.indexOf('-')));labels[i]=java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.DEFAULT,java.text.DateFormat.DEFAULT,Tr.locale(this)).format(new Date(date))+" - "+version.size+" bytes";}
      Tr.builder(this).setTitle(file.getString("name")+" - older copies").setItems(labels,(d,index)->{
       try{CloudDrive.RemoteItem version=versions.get(index);Tr.builder(this).setTitle(getString(R.string.ui_a9ebb279fb8c)).setMessage("Save this version as a separate file on your phone. Your current file and cloud backup stay unchanged.").setNegativeButton(getString(R.string.ui_77dfd2135f4d),null).setPositiveButton(getString(R.string.ui_9056f96b3acd),(dialog,which)->downloadSnapshot(pair,file,version)).show();}catch(Exception e){message("Could not select version.");}
      }).setNegativeButton(getString(R.string.ui_bbfa773e5a63),null).show();
     }catch(Exception e){message("Could not display versions.");}
    });
   }catch(Exception e){runOnUiThread(()->message("Could not load version history. Check your connection and account."));}
  });
 }
 private void downloadSnapshot(JSONObject pair,JSONObject file,CloudDrive.RemoteItem snapshot){
  io.execute(()->{
   java.io.File cached=null;
   try{
    cached=java.io.File.createTempFile("restore-",".tmp",getCacheDir());
    String hash=driveForPair(pair).download(snapshot.id,cached);
    if(!hash.equals(VersionedBackup.snapshotHash(snapshot.name)))throw new java.io.IOException("Stored version checksum mismatch");
    java.io.File ready=cached;
    runOnUiThread(()->{
     if(isFinishing()||isDestroyed()){ready.delete();return;}
     if(pendingSnapshot!=null)pendingSnapshot.delete();pendingSnapshot=ready;pendingSnapshotName=file.optString("name","restored-file");
     startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE,"restored-"+pendingSnapshotName),43);
    });cached=null;
   }catch(Exception e){runOnUiThread(()->message("Could not verify or download the archived version. No file was replaced."));}
   finally{if(cached!=null)cached.delete();}
  });
 }
 private void saveSnapshotCopy(int result,Intent data){
  java.io.File source=pendingSnapshot;pendingSnapshot=null;
  if(source==null)return;
  if(result!=RESULT_OK||data==null||data.getData()==null){source.delete();return;}
  Uri destination=data.getData();
  io.execute(()->{
   try(java.io.InputStream in=new java.io.FileInputStream(source);java.io.OutputStream out=getContentResolver().openOutputStream(destination,"wt")){
    if(out==null)throw new java.io.IOException("Cannot write restored copy");
    byte[] block=new byte[65536];int n;while((n=in.read(block))!=-1)out.write(block,0,n);
    runOnUiThread(()->message("Older version saved as a copy. Your current file is unchanged."));
   }catch(Exception e){runOnUiThread(()->message("Could not save the copy. The selected destination may be incomplete; choose another destination and try again."));}
   finally{source.delete();}
  });
 }
 private void removePair(JSONObject pair){
  Tr.builder(this).setTitle(getString(R.string.ui_595b943788a1))
   .setMessage(getString(R.string.ui_d925cc677136))
   .setNegativeButton(getString(R.string.ui_77dfd2135f4d),null).setPositiveButton(getString(R.string.ui_e963907dac5c),(d,w)->{
    try{
     String id=pair.getString("id");
     WorkManager wm=WorkManager.getInstance(this);
     synchronized(BackupSchedule.class){BackupSchedule.cancel(this,id);Store.remove(this,id);}
     wm.cancelUniqueWork("manual-"+id);
     wm.cancelAllWorkByTag(FolderChangeWork.tag(id,false));
     wm.cancelAllWorkByTag(BackupWorker.retryTag(id));
     FolderChangeWork.reset(this,id,false);
     draw();loadAccount();
    }catch(Exception e){message("Could not remove the folder.");}
   }).show();
 }
 private void chooseLanguage(){
  String[] modes={"auto","en","ar"};
  String[] labels={"Automatic (phone language)","English","العربية"};
  int current=java.util.Arrays.asList(modes).indexOf(Tr.language(this));
  Tr.builder(this).setTitle(getString(R.string.ui_89b86ab0e66f)).setSingleChoiceItems(Tr.all(this,labels),Math.max(0,current),(d,which)->{
   Tr.setLanguage(this,modes[which]);d.dismiss();recreate();
  }).setNegativeButton(getString(R.string.ui_77dfd2135f4d),null).show();
 }
 private void message(String text){if(!isFinishing()&&!isDestroyed())Tr.builder(this).setMessage(text).setPositiveButton("OK",null).show();}
 @Override protected void onSaveInstanceState(Bundle out){super.onSaveInstanceState(out);out.putInt("activeTab",activeTab);out.putString("local",pendingLocal);out.putString("writePair",pendingWriteTree);out.putString("folderQuery",folderQuery);out.putString("openFolder",openFolder);out.putString("editingPair",editingPair);if(pendingSnapshot!=null)out.putString("snapshot",pendingSnapshot.getAbsolutePath());out.putString("snapshotName",pendingSnapshotName);}
 @Override protected void onDestroy(){for(Runnable remove:unwatch)remove.run();unwatch.clear();Store.prefs(this).unregisterOnSharedPreferenceChangeListener(historyListener);io.shutdown();super.onDestroy();}
}
