package com.aly.sahlsync;

import android.app.Activity;
import android.content.Intent;
import android.content.DialogInterface;
import android.net.Uri;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.*;
import androidx.documentfile.provider.DocumentFile;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.SSLHandshakeException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class LanActivity extends Activity {
 @Override protected void attachBaseContext(android.content.Context base){super.attachBaseContext(LocaleHelper.localizedContext(base));}
 private static final int CHOOSE_FOLDER=70, EXPORT_VERSION=71;
 private static final ExecutorService executor=Executors.newSingleThreadExecutor();
 private static boolean running;
 private static volatile boolean stopRequested;
 private androidx.lifecycle.Observer<java.util.List<androidx.work.WorkInfo>> watcher;
 private androidx.lifecycle.LiveData<java.util.List<androidx.work.WorkInfo>> watched;
 @Override protected void onDestroy(){if(watched!=null&&watcher!=null)watched.removeObserver(watcher);ticker.removeCallbacksAndMessages(null);super.onDestroy();}
 private ProgressBar bar,fileBar;
 private Button stop;
 private final android.os.Handler ticker=new android.os.Handler(android.os.Looper.getMainLooper());
 private final Runnable tick=new Runnable(){
  @Override public void run(){
   if(isDestroyed())return;
   boolean active=running||LanRunner.busy;
   if(active!=shownActive){shownActive=active;setControls(!active);if(!active)refresh();}
   if(!active){bar.setVisibility(android.view.View.GONE);fileBar.setVisibility(android.view.View.GONE);bytes.setVisibility(android.view.View.GONE);
    stop.setVisibility(android.view.View.GONE);ticker.postDelayed(this,1000);return;}
   bar.setVisibility(android.view.View.VISIBLE);stop.setVisibility(android.view.View.VISIBLE);
   String now=LanRunner.live;
   if(!now.isEmpty())progress.setText(now);
   int todo=LanFolderSync.todo,done=LanFolderSync.done;
   if(todo>0){bar.setIndeterminate(false);bar.setMax(todo);bar.setProgress(done);}else bar.setIndeterminate(true);
   long total=LanPeer.total,moved=LanPeer.moved;
   if(total>1024*1024&&moved<total){
    fileBar.setVisibility(android.view.View.VISIBLE);fileBar.setMax(1000);fileBar.setProgress((int)(moved*1000/total));
    bytes.setText(LanPeer.current+"  "+(moved>>20)+" / "+(total>>20)+" MB");bytes.setVisibility(android.view.View.VISIBLE);
   }else{fileBar.setVisibility(android.view.View.GONE);bytes.setVisibility(android.view.View.GONE);}
   ticker.postDelayed(this,300);
  }
 };
 private TextView bytes;
 private boolean shownActive;
 private LanPairs pairs;
 private LanPairs.Pair selected;
 private TextView connection,folder,progress,lastRun;
 private Button pair,pick,sync,mode,history,selectPair,addPair,syncAll;
 private String pendingVersion,pendingExportPair,pendingFolderPair;
 private ScrollView pageScroll;
 private String activeDialog;
 private Bundle dialogState;
 private EditText dialogInput;
 private Spinner dialogAuto;
 private CheckBox dialogCharging,dialogDeletions;
 private int[] dialogTime;

 @Override protected void onCreate(Bundle saved){
  super.onCreate(saved);LocaleHelper.applyDirection(this);if(android.os.Build.VERSION.SDK_INT>=33)Api33Back.register(this);
  if(saved!=null){
   pendingVersion=saved.getString("pendingVersion");
   pendingExportPair=saved.getString("pendingExportPair");
   pendingFolderPair=saved.getString("pendingFolderPair");
   activeDialog=saved.getString("activeDialog");dialogState=saved.getBundle("dialogState");
  }
  pairs=new LanPairs(getSharedPreferences("lan-sync",MODE_PRIVATE));
  ScrollView scroll=new ScrollView(this);pageScroll=scroll;
  LinearLayout content=new LinearLayout(this);
  content.setOrientation(LinearLayout.VERTICAL);
  int padding=SahlTheme.dp(this,20);
  content.setPadding(padding,padding,padding,padding);
  scroll.addView(content);
  setContentView(scroll);
  SahlTheme.applySafeInsets(scroll,true);
  SahlTheme.applySystemBarAppearance(this);
  if(saved!=null){int position=saved.getInt("scrollPosition");scroll.post(()->scroll.scrollTo(0,position));}
  content.addView(SahlTheme.label(this,getString(R.string.ui_963f7af47872),26,SahlTheme.TEXT));
  selectPair=SahlTheme.secondary(this,"",this::choosePair);
  content.addView(selectPair);
  addPair=SahlTheme.secondary(this,getString(R.string.ui_27d8b0d8d1b6),this::addPair);
  content.addView(addPair);
  connection=SahlTheme.label(this,"",15,SahlTheme.MUTED);
  content.addView(connection);
  content.addView(SahlTheme.button(this,getString(R.string.ui_98b95b432cfa),this::scanCode));
  pair=SahlTheme.secondary(this,getString(R.string.ui_79f71a6f79c0),()->enterCode(""));
  content.addView(pair);
  folder=SahlTheme.label(this,"",15,SahlTheme.MUTED);
  content.addView(folder);
  pick=SahlTheme.secondary(this,getString(R.string.ui_8ac31eb4fdb4),this::pickFolder);
  content.addView(pick);
  mode=SahlTheme.secondary(this,"",this::chooseMode);
  content.addView(mode);
  options=SahlTheme.secondary(this,getString(R.string.ui_9b74d27adb50),this::chooseOptions);
  content.addView(options);
  sync=SahlTheme.button(this,getString(R.string.ui_2b7d938e6787),()->startSync(false));
  content.addView(sync);
  syncAll=SahlTheme.secondary(this,getString(R.string.ui_09162f826f9f),()->startSync(true));
  content.addView(syncAll);
  history=SahlTheme.secondary(this,getString(R.string.ui_91f86581f16b),this::showVersions);
  removeButton=SahlTheme.secondary(this,getString(R.string.ui_3bde7ed54b83),this::removeSelected);
  removeButton.setTextColor(android.graphics.Color.parseColor("#E8857A"));
  content.addView(history);
  content.addView(removeButton);
  lastRun=SahlTheme.label(this,"",15,SahlTheme.MUTED);
  content.addView(lastRun);
  bar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
  bar.setProgressTintList(android.content.res.ColorStateList.valueOf(SahlTheme.GOLD));
  bar.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(SahlTheme.GOLD));
  bar.setVisibility(android.view.View.GONE);
  content.addView(bar);
  fileBar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
  fileBar.setProgressTintList(android.content.res.ColorStateList.valueOf(SahlTheme.MUTED));
  fileBar.setVisibility(android.view.View.GONE);
  content.addView(fileBar);
  bytes=SahlTheme.label(this,"",13,SahlTheme.MUTED);bytes.setVisibility(android.view.View.GONE);content.addView(bytes);
  progress=SahlTheme.label(this,"",16,SahlTheme.TEXT);
  content.addView(progress);
  stop=SahlTheme.secondary(this,getString(R.string.ui_9e253470c876),()->{
   androidx.work.WorkManager.getInstance(getApplicationContext()).cancelUniqueWork(LanWorker.MANUAL);
   androidx.work.WorkManager.getInstance(getApplicationContext()).cancelAllWorkByTag(LanWorker.MANUAL);
   androidx.work.WorkManager.getInstance(getApplicationContext()).cancelAllWorkByTag(LanWorker.AUTO_TAG);
   try{for(LanPairs.Pair p:pairs.list())LanWorker.schedule(getApplicationContext(),p);}catch(Exception ignored){}   // keep future auto syncs
   progress.setText(Tr.t(this,getString(R.string.ui_fc324642d6d7)));});
  (watched=androidx.work.WorkManager.getInstance(getApplicationContext()).getWorkInfosByTagLiveData(LanWorker.MANUAL)).observeForever(watcher=infos->{
   boolean active=false;String label=null;
   for(androidx.work.WorkInfo info:infos){
    if(!info.getState().isFinished())active=true;
    String value=info.getProgress().getString("label");if(value!=null)label=value;
   }
   boolean was=running;running=active;
   if(active&&label!=null)progress.setText(Tr.t(this,label));
   if(was!=active)refresh();
  });
  stop.setVisibility(android.view.View.GONE);
  content.addView(stop);
  refresh();
  if(saved!=null&&activeDialog!=null){String reopen=activeDialog;scroll.post(()->{if("pairs".equals(reopen))choosePair();else if("mode".equals(reopen))chooseMode();else if("options".equals(reopen))chooseOptions();else if("add".equals(reopen))addPair();else if("code".equals(reopen))enterCode(dialogState==null?"":dialogState.getString("input",""));else if("remove".equals(reopen))removeSelected();else if("versions".equals(reopen))showVersions();});}
 }

 @Override protected void onResume(){super.onResume();if(progress!=null){refresh();ticker.removeCallbacks(tick);ticker.post(tick);}}
 @Override protected void onPause(){ticker.removeCallbacks(tick);super.onPause();}

 private void refresh(){
  try{
   List<LanPairs.Pair> all=pairs.list();
   selected=pairs.get(pairs.activeId());
   if(selected==null)selected=all.get(0);
   selectPair.setText("Folder pair: "+selected.name+" ("+all.size()+")");
   connection.setText(selected.code.isEmpty()?"No PC paired":"PC pairing saved");
   DocumentFile tree=selected.tree.isEmpty()?null:DocumentFile.fromTreeUri(this,Uri.parse(selected.tree));
   folder.setText(tree==null?"No phone folder selected":"Phone folder: "+tree.getName());
   if(!running)progress.setText(selected.result);
   else{ticker.removeCallbacks(tick);ticker.post(tick);}
   lastRun.setText(selected.lastCompleted==0?"":"Last completed sync: "+
    java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.DEFAULT,java.text.DateFormat.DEFAULT,Tr.locale(this)).format(new java.util.Date(selected.lastCompleted)));
   mode.setText("Direction: "+selectedMode().label);
   int icon=selectedMode()==LanFolderSync.Mode.SEND_ONLY?R.drawable.ic_direction_forward:selectedMode()==LanFolderSync.Mode.RECEIVE_ONLY?R.drawable.ic_direction_backward:R.drawable.ic_direction_both;
   mode.setCompoundDrawablesRelativeWithIntrinsicBounds(0,0,icon,0);
   options.setText(Tr.t(this,"Auto sync: ")+Tr.t(this,autoLabel(selected.autoMinutes))
    +(selected.autoMinutes>=1440&&selected.autoTime>=0?String.format(Tr.locale(this)," %02d:%02d",selected.autoTime/60,selected.autoTime%60):"")+" · "+Tr.t(this,selected.deletions?"Deletions sync":"Deletions off"));
   syncAll.setVisibility(all.size()>1?android.view.View.VISIBLE:android.view.View.GONE);
   setControls(!(running||LanRunner.busy));
   LanWorker.schedule(getApplicationContext(),selected);
   Tr.tree(this,getWindow().getDecorView());
   history.setEnabled(!running&&selected.ready());
   sync.setEnabled(!running&&selected.ready());
   syncAll.setEnabled(!running&&all.stream().anyMatch(LanPairs.Pair::ready));
  }catch(Exception error){
   progress.setText(getString(R.string.ui_30ff1dd64a34));
   setControls(false);
  }
 }

 private void setControls(boolean enabled){
  for(Button button:new Button[]{selectPair,addPair,pair,pick,mode,options,sync,syncAll,history,removeButton}){
   button.setEnabled(enabled);button.setAlpha(enabled?1f:0.4f);
  }
 }

 private Button options;
 private static final int[] AUTO={0,15,60,360,1440};
 private static String autoLabel(int minutes){
  return minutes<=0?"Off":minutes<60?"every "+minutes+" min":minutes<1440?"every "+(minutes/60)+" h":"daily";
 }
 private void chooseOptions(){
  LanPairs.Pair target=selected;
  LinearLayout form=new LinearLayout(this);form.setOrientation(LinearLayout.VERTICAL);
  int pad=SahlTheme.dp(this,20);form.setPadding(pad,pad,pad,0);
  form.addView(SahlTheme.label(this,getString(R.string.ui_3470574d3e31),15,SahlTheme.TEXT));
  Spinner auto=new Spinner(this);dialogAuto=auto;
  String[] labels=new String[AUTO.length];for(int i=0;i<AUTO.length;i++)labels[i]=autoLabel(AUTO[i]);
  ArrayAdapter<String> adapter=new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,Tr.all(this,labels));auto.setAdapter(adapter);
  for(int i=0;i<AUTO.length;i++)if(AUTO[i]==target.autoMinutes)auto.setSelection(i);
  form.addView(auto);
  int[] time={dialogState!=null&&"options".equals(activeDialog)?dialogState.getInt("time",21*60):target.autoTime>=0?target.autoTime:21*60};dialogTime=time;
  Button pickTime=SahlTheme.secondary(this,"",()->{});
  Runnable label=()->pickTime.setText(Tr.t(this,"Time: ")+String.format(Tr.locale(this),"%02d:%02d",time[0]/60,time[0]%60));
  label.run();
  pickTime.setOnClickListener(v->new android.app.TimePickerDialog(this,(view,h,m)->{time[0]=h*60+m;label.run();},time[0]/60,time[0]%60,
   android.text.format.DateFormat.is24HourFormat(this)).show());
  form.addView(pickTime);
  auto.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
   @Override public void onItemSelected(AdapterView<?> p,android.view.View v,int position,long id){pickTime.setVisibility(AUTO[position]>=1440?android.view.View.VISIBLE:android.view.View.GONE);}
   @Override public void onNothingSelected(AdapterView<?> p){}
  });
  CheckBox charging=new CheckBox(this);charging.setText(getString(R.string.ui_52bbd9740b7e));charging.setChecked(target.autoCharging);form.addView(charging);
  CheckBox deletions=new CheckBox(this);deletions.setText(getString(R.string.ui_9134cea66efc));
  deletions.setChecked(target.deletions);form.addView(deletions);
  EditText name=new EditText(this);name.setHint(getString(R.string.ui_0040bd6a06aa));name.setText(target.name);name.setSingleLine(true);form.addView(name);
  dialogInput=name;dialogCharging=charging;dialogDeletions=deletions;
  if(dialogState!=null&&"options".equals(activeDialog)){auto.setSelection(dialogState.getInt("auto"));charging.setChecked(dialogState.getBoolean("charging"));deletions.setChecked(dialogState.getBoolean("deletions"));name.setText(dialogState.getString("input",target.name));}
  activeDialog="options";dialogState=null;
  SahlTheme.SahlDialog optionsDialog=Tr.builder(this).setTitle(getString(R.string.ui_6bf5da9c080b)).setView(form).setNegativeButton(getString(R.string.ui_77dfd2135f4d),null).setPositiveButton(getString(R.string.ui_efc007a393f6),(d,w)->{
   target.autoMinutes=AUTO[auto.getSelectedItemPosition()];
   target.autoTime=target.autoMinutes>=1440?time[0]:-1;
   target.autoCharging=charging.isChecked();
   target.deletions=deletions.isChecked();
   String title=name.getText().toString().trim();if(!title.isEmpty())target.name=title;
   try{pairs.update(target);LanWorker.schedule(getApplicationContext(),target);}catch(Exception e){progress.setText(getString(R.string.ui_fbbd58dcd7d8));}
   refresh();
  }).create();
  optionsDialog.setOnDismissListener(d->activeDialog=null);optionsDialog.show();
 }

 private Button removeButton;
 private void removeSelected(){
  LanPairs.Pair target=selected;
  if(target==null)return;
  activeDialog="remove";
  SahlTheme.SahlDialog removeDialog=Tr.builder(this).setTitle(getString(R.string.ui_595b943788a1))
   .setMessage(getString(R.string.ui_205756bdd206))
   .setNegativeButton(getString(R.string.ui_77dfd2135f4d),null).setPositiveButton(getString(R.string.ui_e963907dac5c),(d,w)->{
    try{
     target.autoMinutes=0;LanWorker.schedule(getApplicationContext(),target);
     pairs.remove(target.id);
     if(pairs.list().isEmpty())pairs.add("Folder pair 1");
     refresh();
    }catch(Exception e){progress.setText("Could not remove the folder.");}
   }).create();
  removeDialog.setOnDismissListener(d->activeDialog=null);removeDialog.show();
 }

 private void choosePair(){
  try{
   List<LanPairs.Pair> all=pairs.list();
   String[] names=new String[all.size()];
   for(int i=0;i<names.length;i++)names[i]=all.get(i).name;
   activeDialog="pairs";
   SahlTheme.SahlDialog dialog=Tr.builder(this).setTitle(getString(R.string.ui_8d94bbf31527)).setItems(names,(selectedDialog,index)->{
    pairs.select(all.get(index).id);
    refresh();
   }).setNegativeButton(getString(R.string.ui_bbfa773e5a63),null).create();
   dialog.setOnDismissListener(d->activeDialog=null);dialog.show();
  }catch(Exception error){activeDialog=null;progress.setText("Could not open folder pairs.");}
 }

 private void addPair(){
  EditText name=new EditText(this);
  name.setSingleLine(true);
  name.setHint(getString(R.string.ui_0040bd6a06aa));dialogInput=name;
  if(dialogState!=null)name.setText(dialogState.getString("input",""));
  activeDialog="add";dialogState=null;
  SahlTheme.SahlDialog addDialog=Tr.builder(this).setTitle(getString(R.string.ui_27d8b0d8d1b6)).setView(name)
   .setPositiveButton(getString(R.string.ui_61cc55aa0453),(dialog,which)->{
    try{
     String label=name.getText().toString().trim();
     if(label.isEmpty())label="Folder pair "+(pairs.list().size()+1);
     pairs.select(pairs.add(label).id);
     refresh();
    }catch(Exception error){progress.setText("Could not add the folder pair.");}
   }).setNegativeButton(getString(R.string.ui_77dfd2135f4d),null).create();
  addDialog.setOnDismissListener(d->activeDialog=null);addDialog.show();
 }

 private void pickFolder(){
  pendingFolderPair=selected.id;
  startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
   |Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),CHOOSE_FOLDER);
 }

 private boolean sameCredential(String first,String second){
  String[] a=first.split("\\s+"),b=second.split("\\s+");
  return a.length==4&&b.length==4&&a[2].equals(b[2])&&a[3].equals(b[3]);
 }

 private void scanCode(){
  new com.google.zxing.integration.android.IntentIntegrator(this)
   .setDesiredBarcodeFormats(com.google.zxing.integration.android.IntentIntegrator.QR_CODE)
   .setPrompt("Scan the QR shown in Sahl Sync on your PC").setBeepEnabled(false).setOrientationLocked(false).initiateScan();
 }

 private void enterCode(String value){
  LanPairs.Pair target=selected;
  EditText input=new EditText(this);
  input.setSingleLine(true);
  input.setHint(getString(R.string.ui_b8238ad9cb98));
  input.setText(value);dialogInput=input;activeDialog="code";dialogState=null;
  SahlTheme.SahlDialog dialog=Tr.builder(this).setTitle(getString(R.string.ui_34eb730506c8)).setView(input)
   .setPositiveButton(getString(R.string.ui_efc007a393f6),null).setNegativeButton(getString(R.string.ui_77dfd2135f4d),null).create();
  dialog.setOnDismissListener(d->activeDialog=null);
  dialog.setOnShowListener(ignored->dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(view->{
   String code=input.getText().toString().trim();
   try{
    LanPeer peer=new LanPeer(code);
    dialog.getButton(DialogInterface.BUTTON_POSITIVE).setEnabled(false);
    setControls(false);
    executor.execute(()->{
     boolean verified;
     try{peer.verifyPairing();verified=true;}catch(Exception error){verified=false;}
     boolean ready=verified;
     runOnUiThread(()->{
      if(isDestroyed())return;
      refresh();
      if(!dialog.isShowing())return;
      if(!ready){
       input.setError("Could not verify the PC. Check Wi-Fi and the pairing code.");
       dialog.getButton(DialogInterface.BUTTON_POSITIVE).setEnabled(true);
       return;
      }
      try{
       if(!sameCredential(target.code,code)){
        target.legacyArchive=false;
        target.archiveKey=UUID.randomUUID().toString();
        target.result="";
        target.lastCompleted=0;
       }
       target.code=code;
       pairs.update(target);
      }catch(Exception error){progress.setText("Could not save pairing.");return;}
      dialog.dismiss();
      refresh();
     });
    });
   }catch(Exception error){input.setError("Enter the full pairing code shown on your PC.");}
  }));
  dialog.show();
 }

 @SuppressWarnings("deprecation")
 @Override protected void onActivityResult(int request,int result,Intent data){
  super.onActivityResult(request,result,data);
  com.google.zxing.integration.android.IntentResult scan=
   com.google.zxing.integration.android.IntentIntegrator.parseActivityResult(request,result,data);
  if(scan!=null){if(scan.getContents()!=null)enterCode(scan.getContents().trim());return;}
  if(request==EXPORT_VERSION){
   String version=pendingVersion;
   pendingVersion=null;
   String pairId=pendingExportPair;
   pendingExportPair=null;
   if(version!=null&&pairId!=null&&result==RESULT_OK&&data!=null&&data.getData()!=null)exportVersion(pairId,version,data.getData());
   return;
  }
  if(request!=CHOOSE_FOLDER)return;
  String pairId=pendingFolderPair;
  pendingFolderPair=null;
  if(pairId==null||result!=RESULT_OK||data==null||data.getData()==null)return;
  try{
   LanPairs.Pair target=pairs.get(pairId);
   if(target==null)return;
   Uri uri=data.getData();
   int required=Intent.FLAG_GRANT_READ_URI_PERMISSION;
   if(LanFolderSync.Mode.from(target.mode)!=LanFolderSync.Mode.SEND_ONLY)required|=Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
   if((data.getFlags()&required)!=required)throw new SecurityException();
   if((data.getFlags()&Intent.FLAG_GRANT_WRITE_URI_PERMISSION)!=0){
    getContentResolver().takePersistableUriPermission(uri,
     Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
   }else{
    getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);
   }
   setControls(false);
   executor.execute(()->remapFolder(pairId,uri));
  }catch(Exception error){progress.setText("Choose a writable folder on your phone.");}
 }

 private void remapFolder(String id,Uri uri){
  try{
   android.content.Context context=getApplicationContext();
   LanWorker.cancel(context,id);
   synchronized(LanWorker.class){
    synchronized(FolderChangeWork.class){
     LanWorker.cancel(context,id);
     LanPairs.Pair target=pairs.get(id);
     if(target!=null){
      target.remap(uri.toString(),key->Store.forgetLanState(context,key));
      pairs.update(target);
      FolderChangeWork.reset(context,id,true);
      LanWorker.schedule(context,target);
     }
    }
   }
   runOnUiThread(()->{if(!isDestroyed()){setControls(true);refresh();}});
  }catch(Exception error){
   runOnUiThread(()->{if(!isDestroyed()){setControls(true);progress.setText("Could not change the phone folder.");}});
  }
 }

 @Override protected void onSaveInstanceState(Bundle out){
  super.onSaveInstanceState(out);
  if(pageScroll!=null)out.putInt("scrollPosition",pageScroll.getScrollY());
  out.putString("activeDialog",activeDialog);
  if(activeDialog!=null){Bundle state=new Bundle();
   if(("add".equals(activeDialog)||"code".equals(activeDialog)||"options".equals(activeDialog))&&dialogInput!=null)state.putString("input",dialogInput.getText().toString());
   if("options".equals(activeDialog)){state.putInt("auto",dialogAuto.getSelectedItemPosition());state.putInt("time",dialogTime[0]);state.putBoolean("charging",dialogCharging.isChecked());state.putBoolean("deletions",dialogDeletions.isChecked());}
   out.putBundle("dialogState",state);
  }
  out.putString("pendingVersion",pendingVersion);
  out.putString("pendingExportPair",pendingExportPair);
  out.putString("pendingFolderPair",pendingFolderPair);
 }

 private LanFolderSync.Mode selectedMode(){
  return LanFolderSync.Mode.from(selected.mode);
 }

 private void chooseMode(){
  LanPairs.Pair target=selected;
  LanFolderSync.Mode[] modes=LanFolderSync.Mode.values();
  String[] labels=new String[modes.length];
  for(int i=0;i<modes.length;i++)labels[i]=modes[i].label;
  activeDialog="mode";
  SahlTheme.SahlDialog modeDialog=Tr.builder(this).setTitle(getString(R.string.ui_0868d1c513f8))
   .setSingleChoiceItems(labels,selectedMode().ordinal(),(dialog,index)->{
    try{
     target.mode=modes[index].name();
     pairs.update(target);
     dialog.dismiss();
     refresh();
    }catch(Exception error){progress.setText("Could not save the sync mode.");}
   }).setNegativeButton(getString(R.string.ui_77dfd2135f4d),null).create();
  modeDialog.setOnDismissListener(d->activeDialog=null);modeDialog.show();
 }

 private String archiveKey(LanPairs.Pair item,LanPeer peer){return LanRunner.archiveKey(item,peer);}

 private LanVersions versions(LanPairs.Pair item)throws Exception{
  return new LanVersions(getApplicationContext(),archiveKey(item,new LanPeer(item.code)),item.tree);
 }

 private void showVersions(){
  activeDialog="versions";
  LanPairs.Pair target=selected;
  executor.execute(()->{
   try{
    List<LanVersions.Version> versions=versions(target).list();
    runOnUiThread(()->{
     if(isDestroyed())return;
     SahlTheme.DialogBuilder dialog=Tr.builder(this).setTitle(getString(R.string.ui_91f86581f16b));
     if(versions.isEmpty())dialog.setMessage(getString(R.string.ui_57e21e2eeb05));
     else{
      String[] labels=new String[versions.size()];
      java.text.DateFormat date=java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.DEFAULT,java.text.DateFormat.DEFAULT,Tr.locale(this));
      for(int i=0;i<labels.length;i++){
       LanVersions.Version version=versions.get(i);
       labels[i]=version.path+"\n"+version.side+" · "+date.format(new java.util.Date(version.savedAt));
      }
      dialog.setItems(labels,(ignored,index)->{
       LanVersions.Version version=versions.get(index);
       pendingVersion=version.id;
       pendingExportPair=target.id;
       String name=version.path.substring(version.path.lastIndexOf('/')+1);
       startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
        .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE,"older-"+name),EXPORT_VERSION);
      });
     }
     SahlTheme.SahlDialog versionsDialog=dialog.setNegativeButton(getString(R.string.ui_bbfa773e5a63),null).create();
     versionsDialog.setOnDismissListener(d->activeDialog=null);versionsDialog.show();
    });
   }catch(Exception error){
    runOnUiThread(()->{if(!isDestroyed()){activeDialog=null;progress.setText("Could not open Version history.");}});
   }
  });
 }

 private void exportVersion(String pairId,String id,Uri destination){
  LanPairs.Pair target;
  try{target=pairs.get(pairId);}catch(Exception error){progress.setText("Could not load this folder pair.");return;}
  if(target==null)return;
  executor.execute(()->{
   String message="Could not export the older copy.";
   try{
    LanVersions historyStore=versions(target);
    for(LanVersions.Version version:historyStore.list()){
     if(!version.id.equals(id))continue;
     historyStore.export(getApplicationContext(),destination,version);
     message="Older copy saved.";
     break;
    }
   }catch(Exception ignored){/* Report export failure below. */}
   String result=message;
   runOnUiThread(()->{if(!isDestroyed())Toast.makeText(this,result,Toast.LENGTH_LONG).show();});
  });
 }

 private void startSync(boolean all){
  if(running)return;
  if(LanRunner.busy){progress.setText(Tr.t(this,getString(R.string.ui_0c893fa7021f)));return;}
  List<LanPairs.Pair> queue=new ArrayList<>();
  try{
   if(all){
    for(LanPairs.Pair item:pairs.list())if(item.ready())queue.add(item);
   }else if(selected.ready())queue.add(selected);
  }catch(Exception error){progress.setText(getString(R.string.ui_30ff1dd64a34));return;}
  if(queue.isEmpty())return;
  List<String> ids=new ArrayList<>();for(LanPairs.Pair item:queue)ids.add(item.id);
  LanWorker.runNow(getApplicationContext(),ids);
  running=true;
  progress.setText(Tr.t(this,getString(R.string.ui_e5f58095ac29)));
  refresh();
 }
}
