package com.aly.sahlsync;

import android.Manifest;
import android.app.Activity;
import android.app.role.RoleManager;
import android.content.*;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.provider.Telephony;
import android.view.View;
import android.widget.*;
import androidx.documentfile.provider.DocumentFile;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;
import java.util.*;
import java.util.concurrent.*;

/** Messages, call log and app list backup and restore. Also opened if Android hands an SMS to Sahl Sync during a restore. */
public final class PhoneDataActivity extends Activity {
 @Override protected void attachBaseContext(android.content.Context base){super.attachBaseContext(LocaleHelper.localizedContext(base));}
 private static final int FOLDER=1,PERMS=2,RESTORE_FILE=3,ROLE=4,APPS_FILE=5,CALL_PERMS=6;
 private static final int[] KEEP={3,5,10,30,0},AUTO={0,1,7,30};
 private SharedPreferences prefs;
 private TextView folderLabel,status,last;
 private Button backup,stop,nextApp;
 private ProgressBar bar;
 private Uri pendingRestore;
 private boolean restoreMessages,restoreCalls,restoreDialogOpen,smsDialogOpen;
 private final Deque<PhoneData.App> missing=new ArrayDeque<>();
 private final ExecutorService worker=Executors.newSingleThreadExecutor();
 private androidx.lifecycle.LiveData<List<WorkInfo>> watched;
 private androidx.lifecycle.Observer<List<WorkInfo>> watcher;

 static boolean granted(Context c,String permission){return c.checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED;}

 @Override protected void onCreate(Bundle state){
  super.onCreate(state);LocaleHelper.applyDirection(this);if(android.os.Build.VERSION.SDK_INT>=33)Api33Back.register(this);
  prefs=PhoneDataWorker.prefs(this);
  if(state!=null){
   pendingRestore=state.getParcelable("pendingRestore");restoreMessages=state.getBoolean("restoreMessages");restoreCalls=state.getBoolean("restoreCalls");restoreDialogOpen=state.getBoolean("restoreDialogOpen");smsDialogOpen=state.getBoolean("smsDialogOpen");
   ArrayList<String> packages=state.getStringArrayList("missingPackages");
   if(packages!=null)for(String name:packages)missing.add(new PhoneData.App("",name,"","",false));
  }
  if(Intent.ACTION_SENDTO.equals(getIntent().getAction())||Intent.ACTION_SEND.equals(getIntent().getAction())){
   showSwitchBack();
   return;
  }
  LinearLayout content=new LinearLayout(this);content.setOrientation(LinearLayout.VERTICAL);
  int pad=SahlTheme.dp(this,20);content.setPadding(pad,pad,pad,pad);
  ScrollView scroll=new ScrollView(this);scroll.setBackgroundColor(SahlTheme.TOP);scroll.addView(content);
  setContentView(scroll);
  SahlTheme.applySafeInsets(scroll,true);
  SahlTheme.applySystemBarAppearance(this);

  content.addView(SahlTheme.label(this,getString(R.string.ui_1bf4abc889bc),26,SahlTheme.TEXT));
  content.addView(SahlTheme.label(this,getString(R.string.ui_35c11339c61f),14,SahlTheme.MUTED));

  LinearLayout where=SahlTheme.card(this);content.addView(where);
  where.addView(SahlTheme.label(this,getString(R.string.ui_2a33df93a2f3),16,SahlTheme.TEXT));
  folderLabel=SahlTheme.label(this,"",14,SahlTheme.MUTED);where.addView(folderLabel);
  where.addView(SahlTheme.secondary(this,getString(R.string.ui_00012d7f8933),()->{
   startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
    |Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),FOLDER);
  }));

  LinearLayout what=SahlTheme.card(this);content.addView(what);
  what.addView(SahlTheme.label(this,getString(R.string.ui_4f534885b55d),16,SahlTheme.TEXT));
  what.addView(check("SMS & MMS (with attachments)","sms",true));
  what.addView(check("Call log","calls",true));
  what.addView(check("App list (to reinstall later)","apps",true));
  what.addView(check("Also save APK files (bigger; for apps not from Play Store)","apks",false));
  what.addView(SahlTheme.label(this,getString(R.string.ui_5c866a681644),15,SahlTheme.TEXT));
  what.addView(spinner(new String[]{"3","5","10","30","All"},KEEP,"keep",10));
  what.addView(SahlTheme.label(this,getString(R.string.ui_63c9d2eb5520),15,SahlTheme.TEXT));
  what.addView(spinner(new String[]{"Off","Every day","Every week","Every month"},AUTO,"autoDays",0));

  backup=SahlTheme.button(this,getString(R.string.ui_527bf1aa5d0c),this::startBackup);content.addView(backup);
  bar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);bar.setIndeterminate(true);
  bar.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(SahlTheme.GOLD));bar.setVisibility(View.GONE);content.addView(bar);
  status=SahlTheme.label(this,"",14,SahlTheme.TEXT);content.addView(status);
  stop=SahlTheme.secondary(this,getString(R.string.ui_9e253470c876),()->WorkManager.getInstance(this).cancelUniqueWork(PhoneDataWorker.NOW));
  stop.setVisibility(View.GONE);content.addView(stop);
  last=SahlTheme.label(this,"",13,SahlTheme.MUTED);content.addView(last);

  LinearLayout restore=SahlTheme.card(this);content.addView(restore);
  restore.addView(SahlTheme.label(this,getString(R.string.ui_3cbe6d6b9a8d),16,SahlTheme.TEXT));
  restore.addView(SahlTheme.label(this,getString(R.string.ui_575ff8c0364b),13,SahlTheme.MUTED));
  restore.addView(SahlTheme.secondary(this,getString(R.string.ui_2bbb9ee7c336),()->pick(RESTORE_FILE,"application/zip")));
  restore.addView(SahlTheme.secondary(this,getString(R.string.ui_e746ff6d9018),()->pick(APPS_FILE,"application/json")));
  nextApp=SahlTheme.button(this,"",this::openNextApp);nextApp.setVisibility(View.GONE);restore.addView(nextApp);
  if(!missing.isEmpty()){nextApp.setText(Tr.t(this,getString(R.string.ui_5cbeda22f5ec))+" ("+missing.size()+")");nextApp.setVisibility(View.VISIBLE);}

  (watched=WorkManager.getInstance(getApplicationContext()).getWorkInfosForUniqueWorkLiveData(PhoneDataWorker.NOW)).observeForever(watcher=infos->{
   boolean running=false;String label=null;
   for(WorkInfo info:infos){if(!info.getState().isFinished())running=true;String v=info.getProgress().getString("label");if(v!=null)label=v;}
   setRunning(running,label);
  });
  refresh();
  if(restoreDialogOpen&&pendingRestore!=null)showRestoreOptions();
  else if(smsDialogOpen&&pendingRestore!=null)beginRestore();
 }

 @Override protected void onSaveInstanceState(Bundle out){
  super.onSaveInstanceState(out);out.putParcelable("pendingRestore",pendingRestore);out.putBoolean("restoreMessages",restoreMessages);out.putBoolean("restoreCalls",restoreCalls);out.putBoolean("restoreDialogOpen",restoreDialogOpen);out.putBoolean("smsDialogOpen",smsDialogOpen);
  ArrayList<String> packages=new ArrayList<>();for(PhoneData.App app:missing)packages.add(app.packageName);out.putStringArrayList("missingPackages",packages);
 }
 @Override protected void onDestroy(){if(watched!=null&&watcher!=null)watched.removeObserver(watcher);worker.shutdownNow();super.onDestroy();}
 @Override protected void onResume(){super.onResume();if(prefs!=null&&folderLabel!=null)refresh();}

 private CheckBox check(String text,String key,boolean fallback){
  CheckBox box=new CheckBox(this);box.setText(Tr.t(this,text));box.setTextColor(SahlTheme.TEXT);box.setChecked(prefs.getBoolean(key,fallback));
  box.setOnCheckedChangeListener((v,on)->prefs.edit().putBoolean(key,on).apply());
  return box;
 }

 private Spinner spinner(String[] labels,int[] values,String key,int fallback){
  Spinner spinner=new Spinner(this);
  spinner.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,Tr.all(this,labels)));
  int current=prefs.getInt(key,fallback);
  for(int i=0;i<values.length;i++)if(values[i]==current)spinner.setSelection(i);
  spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
   @Override public void onItemSelected(AdapterView<?> p,View v,int position,long id){
    prefs.edit().putInt(key,values[position]).apply();PhoneDataWorker.schedule(getApplicationContext());
   }
   @Override public void onNothingSelected(AdapterView<?> p){}
  });
  return spinner;
 }

 private void refresh(){
  String tree=prefs.getString("folder",null);
  DocumentFile folder=tree==null?null:DocumentFile.fromTreeUri(this,Uri.parse(tree));
  folderLabel.setText(folder==null?Tr.t(this,getString(R.string.ui_d18681863b7d)):String.valueOf(folder.getName()));
  long time=prefs.getLong("lastTime",0);
  String result=prefs.getString("last","");
  last.setText(result.isEmpty()?"":(time>0?Tr.t(this,getString(R.string.ui_b40857140aba))+android.text.format.DateFormat.getDateFormat(this).format(new Date(time))
   +" "+android.text.format.DateFormat.getTimeFormat(this).format(new Date(time))+"\n":"")+result);
  Tr.tree(this,getWindow().getDecorView());
 }

 private void setRunning(boolean running,String label){
  backup.setEnabled(!running);backup.setAlpha(running?0.4f:1f);
  bar.setVisibility(running?View.VISIBLE:View.GONE);stop.setVisibility(running?View.VISIBLE:View.GONE);
  status.setText(running?(label==null?Tr.t(this,getString(R.string.ui_e5f58095ac29)):label):"");
  if(!running)refresh();
 }

 // ------------------------------------------------ backup

 private void startBackup(){
  if(prefs.getString("folder",null)==null){toast(getString(R.string.ui_46428a1856c3));return;}
  List<String> needed=new ArrayList<>();
  if(prefs.getBoolean("sms",true)&&!granted(this,Manifest.permission.READ_SMS))needed.add(Manifest.permission.READ_SMS);
  if(prefs.getBoolean("calls",true)&&!granted(this,Manifest.permission.READ_CALL_LOG))needed.add(Manifest.permission.READ_CALL_LOG);
  if(!needed.isEmpty()){requestPermissions(needed.toArray(new String[0]),PERMS);return;}
  PhoneDataWorker.runNow(getApplicationContext());
 }

 @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){
  super.onRequestPermissionsResult(request,permissions,results);
  if(request==PERMS)PhoneDataWorker.runNow(getApplicationContext());   // Items without permission are skipped.
  if(request==CALL_PERMS)beginRestore();
 }

 // ------------------------------------------------ restore messages & calls

 private void pick(int request,String mime){
  startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime.equals("application/zip")?"*/*":mime),request);
 }

 private void askWhatToRestore(Uri file){
  pendingRestore=file;
  restoreMessages=true;restoreCalls=true;showRestoreOptions();
 }

 private void showRestoreOptions(){
  restoreDialogOpen=true;
  boolean[] choice={restoreMessages,restoreCalls};
  SahlTheme.SahlDialog dialog=Tr.builder(this).setTitle(getString(R.string.ui_3cbe6d6b9a8d))
   .setMultiChoiceItems(Tr.all(this,new String[]{"SMS & MMS","Call log"}),choice,(d,w,on)->{if(w==0)restoreMessages=on;else restoreCalls=on;})
   .setNegativeButton(getString(R.string.ui_77dfd2135f4d),null).setPositiveButton(getString(R.string.ui_3cbe6d6b9a8d),(d,w)->{
    restoreDialogOpen=false;
    if(restoreCalls&&!granted(this,Manifest.permission.WRITE_CALL_LOG)){
     requestPermissions(new String[]{Manifest.permission.WRITE_CALL_LOG,Manifest.permission.READ_CALL_LOG},CALL_PERMS);return;
    }
    beginRestore();
   }).create();
  dialog.setOnDismissListener(d->restoreDialogOpen=false);dialog.show();
 }

 private boolean isDefaultSms(){return getPackageName().equals(Telephony.Sms.getDefaultSmsPackage(this));}

 private void beginRestore(){
  if(restoreMessages&&!isDefaultSms()){
   smsDialogOpen=true;
   SahlTheme.SahlDialog smsDialog=Tr.builder(this).setTitle(getString(R.string.ui_a088273663e6))
    .setMessage(getString(R.string.ui_c52def567307))
    .setNegativeButton(getString(R.string.ui_77dfd2135f4d),null).setPositiveButton(getString(R.string.ui_2e02623966f9),(d,w)->{
     prefs.edit().putString("previousSms",Telephony.Sms.getDefaultSmsPackage(this)).apply();
     if(Build.VERSION.SDK_INT>=29){
      RoleManager roles=getSystemService(RoleManager.class);
      startActivityForResult(roles.createRequestRoleIntent(RoleManager.ROLE_SMS),ROLE);
     }else{
      startActivityForResult(new Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT).putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME,getPackageName()),ROLE);
     }
    }).create();
   smsDialog.setOnDismissListener(d->smsDialogOpen=false);smsDialog.show();
   return;
  }
  smsDialogOpen=false;runRestore();
 }

 private void runRestore(){
  Uri file=pendingRestore;boolean messages=restoreMessages&&isDefaultSms(),calls=restoreCalls&&granted(this,Manifest.permission.WRITE_CALL_LOG);
  setRunning(true,Tr.t(this,getString(R.string.ui_90190b48d62f)));stop.setVisibility(View.GONE);
  worker.execute(()->{
   String result;
   try{result=new PhoneData(getApplicationContext(),label->runOnUiThread(()->status.setText(label))).importMessages(file,messages,calls);}
   catch(Exception e){result="Restore failed: "+e.getMessage();}
   String done=result;
   runOnUiThread(()->{
    if(isDestroyed())return;
    setRunning(false,null);
    prefs.edit().putString("last",done).apply();refresh();
    if(isDefaultSms())showSwitchBack();
    else Tr.builder(this).setTitle(getString(R.string.ui_3cbe6d6b9a8d)).setMessage(done).setPositiveButton(getString(R.string.ui_bbfa773e5a63),null).show();
   });
  });
 }

 /** After a restore (or if a messages app action lands here): send the user to pick their messages app again. */
 private void showSwitchBack(){
  String previous=prefs.getString("previousSms",null);
  String name=previous;
  try{name=String.valueOf(getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(previous,0)));}catch(Exception ignored){}
  Tr.builder(this).setTitle(getString(R.string.ui_2b9acb29b7df))
   .setMessage(Tr.t(this,getString(R.string.ui_69329e9163db))+(name==null?".":": "+name+"."))
   .setCancelable(false).setPositiveButton(getString(R.string.ui_fd7108f8312a),(d,w)->{
    if(Build.VERSION.SDK_INT<29&&previous!=null){
     startActivity(new Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT).putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME,previous));
    }else{
     try{startActivity(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS));}
     catch(Exception e){startActivity(new Intent(Settings.ACTION_SETTINGS));}
    }
   }).show();
 }

 // ------------------------------------------------ apps

 private void showAppList(Uri file){
  worker.execute(()->{
   try{
    List<PhoneData.App> apps=new PhoneData(getApplicationContext(),l->{}).readAppList(file);
    List<PhoneData.App> notInstalled=new ArrayList<>();
    for(PhoneData.App a:apps)if(!a.installed)notInstalled.add(a);
    runOnUiThread(()->chooseApps(apps.size(),notInstalled));
   }catch(Exception e){runOnUiThread(()->toast("This is not a Sahl Sync app list."));}
  });
 }

 private void chooseApps(int total,List<PhoneData.App> notInstalled){
  if(notInstalled.isEmpty()){toast(Tr.t(this,getString(R.string.ui_b304511c5e70)));return;}
  String[] names=new String[notInstalled.size()];boolean[] chosen=new boolean[names.length];
  for(int i=0;i<names.length;i++){names[i]=notInstalled.get(i).name;chosen[i]=true;}
  Tr.builder(this).setTitle(Tr.t(this,getString(R.string.ui_cc4972fb0628))+names.length+" / "+total)
   .setMultiChoiceItems(names,chosen,(d,w,on)->chosen[w]=on)
   .setNegativeButton(getString(R.string.ui_77dfd2135f4d),null).setPositiveButton(getString(R.string.ui_fd6c3ebf7bef),(d,w)->{
    missing.clear();
    for(int i=0;i<names.length;i++)if(chosen[i])missing.add(notInstalled.get(i));
    openNextApp();
   }).show();
 }

 /** Opens each missing app's store page in turn; come back and tap the button for the next one. */
 private void openNextApp(){
  PhoneData.App app=missing.pollFirst();
  if(app==null){nextApp.setVisibility(View.GONE);return;}
  nextApp.setText(Tr.t(this,getString(R.string.ui_5cbeda22f5ec))+" ("+missing.size()+")");
  nextApp.setVisibility(missing.isEmpty()?View.GONE:View.VISIBLE);
  try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("market://details?id="+app.packageName)));}
  catch(ActivityNotFoundException e){startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("https://play.google.com/store/apps/details?id="+app.packageName)));}
 }

 // ------------------------------------------------ results

 @Override protected void onActivityResult(int request,int result,Intent data){
  super.onActivityResult(request,result,data);
  if(request==ROLE){
   if(isDefaultSms())runRestore();else if(restoreCalls)runRestoreCallsOnly();
   return;
  }
  if(result!=RESULT_OK||data==null||data.getData()==null)return;
  Uri uri=data.getData();
  if(request==FOLDER){
   try{
    int required=Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
    if((data.getFlags()&required)!=required)throw new SecurityException("Missing folder grant");
    getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
    boolean granted=false;
    for(android.content.UriPermission grant:getContentResolver().getPersistedUriPermissions())
     if(grant.getUri().equals(uri)&&grant.isReadPermission()&&grant.isWritePermission())granted=true;
    if(!granted)throw new SecurityException("Folder grant was not persisted");
   }catch(SecurityException error){toast(getString(R.string.phone_folder_grant_failed));return;}
   prefs.edit().putString("folder",uri.toString()).apply();
   PhoneDataWorker.schedule(getApplicationContext());
   refresh();
  }else if(request==RESTORE_FILE)askWhatToRestore(uri);
  else if(request==APPS_FILE)showAppList(uri);
 }

 private void runRestoreCallsOnly(){restoreMessages=false;runRestore();}

 private void toast(String text){Toast.makeText(this,Tr.t(this,text),Toast.LENGTH_LONG).show();}
}
