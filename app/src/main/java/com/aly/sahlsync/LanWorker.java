package com.aly.sahlsync;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.work.*;
import java.util.concurrent.TimeUnit;

/** Background Wi-Fi sync for pairs with Auto sync turned on. Runs only on Wi-Fi. */
public final class LanWorker extends Worker {
 public LanWorker(@NonNull Context context,@NonNull WorkerParameters parameters){super(context,parameters);}

 static String pairTag(String id){return "lan-pair-"+id;}

 static Constraints constraints(LanPairs.Pair pair){
  return new Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED)
   .setRequiresBatteryNotLow(true).setRequiresCharging(pair.autoCharging).build();
 }

 static void cancel(Context context,String id)throws Exception{
  WorkManager manager=WorkManager.getInstance(context);
  manager.cancelUniqueWork("lan-auto-"+id).getResult().get();
  manager.cancelUniqueWork(MANUAL).getResult().get(); // Requests persisted before manual work was pair-scoped.
  manager.cancelAllWorkByTag(pairTag(id)).getResult().get();
  manager.cancelAllWorkByTag(FolderChangeWork.tag(id,true)).getResult().get();
 }

 static void schedule(Context context,LanPairs.Pair pair){
  WorkManager manager=WorkManager.getInstance(context);
  String name="lan-auto-"+pair.id;
  if(pair.autoMinutes<=0||!pair.ready()){manager.cancelUniqueWork(name);return;}
  Constraints constraints=constraints(pair);
  boolean timed=pair.autoMinutes>=1440&&pair.autoTime>=0;
  long delay=0;
  if(timed){
   java.util.Calendar next=java.util.Calendar.getInstance();
   next.set(java.util.Calendar.HOUR_OF_DAY,pair.autoTime/60);next.set(java.util.Calendar.MINUTE,pair.autoTime%60);
   next.set(java.util.Calendar.SECOND,0);next.set(java.util.Calendar.MILLISECOND,0);
   if(next.getTimeInMillis()<=System.currentTimeMillis())next.add(java.util.Calendar.DAY_OF_MONTH,1);
   delay=next.getTimeInMillis()-System.currentTimeMillis();
  }
  // A daily time is applied by re-creating the schedule only when the time changed.
  String key="lan-auto-time-"+pair.id;
  android.content.SharedPreferences marks=context.getSharedPreferences("lan-sync",Context.MODE_PRIVATE);
  String mark=pair.autoMinutes+"@"+pair.autoTime+"@"+pair.autoCharging;
  boolean changed=!mark.equals(marks.getString(key,""));
  marks.edit().putString(key,mark).apply();
  manager.enqueueUniquePeriodicWork(name,changed?ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE:ExistingPeriodicWorkPolicy.UPDATE,
   new PeriodicWorkRequest.Builder(LanWorker.class,Math.max(15,pair.autoMinutes),TimeUnit.MINUTES)
    .setInitialDelay(delay,TimeUnit.MILLISECONDS)
    .setConstraints(constraints).addTag(AUTO_TAG).addTag(pairTag(pair.id)).setInputData(new Data.Builder().putString("pair",pair.id).build()).build());
 }

 static final String MANUAL="lan-manual",AUTO_TAG="lan-auto";

 /** "Sync now": runs as a background job, so it keeps going after you leave the app. */
 static void runNow(Context context,java.util.List<String> ids){
  WorkManager manager=WorkManager.getInstance(context);
  synchronized(FolderChangeWork.class){
   for(String id:ids){
    Data data=new Data.Builder().putString("pair",id).putBoolean("manual",true).build();
    manager.enqueueUniqueWork(MANUAL+"-"+id,ExistingWorkPolicy.KEEP,
     new OneTimeWorkRequest.Builder(LanWorker.class).setInputData(data).addTag(MANUAL).addTag(pairTag(id))
      .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build());
   }
  }
 }

 /** Needed for expedited work on older Android: the notification shown while starting. */
 @NonNull @Override public ForegroundInfo getForegroundInfo(){
  Context context=getApplicationContext();
  return BackupNotifications.lanRunning(context,0x2A11,Tr.t(context,"Syncing with PC: "),Tr.t(context,"Starting…"),0,0,
   WorkManager.getInstance(context).createCancelPendingIntent(getId()));
 }

 private boolean foregroundAttempted,foregroundActive;
 private long lastProgressMs,lastNotifMs;
 private void promote()throws InterruptedException{
  if(foregroundAttempted)return;
  foregroundAttempted=true;
  try{
   setForegroundAsync(getForegroundInfo()).get();
   foregroundActive=true;
  }catch(java.util.concurrent.ExecutionException|IllegalStateException|SecurityException error){
   android.util.Log.w("SahlSync","LAN foreground promotion rejected; continuing as scheduled work.",error);
  }
 }
 private void show(Context context,String title,String text){
  long now=System.currentTimeMillis();
  if(now-lastProgressMs>=250){
   lastProgressMs=now;
   String label=title+"\n"+Tr.t(context,text);
   setProgressAsync(new Data.Builder().putString("label",label.length()>1500?label.substring(0,1500):label).build());
  }
  if(foregroundActive&&now-lastNotifMs>=800&&BackupNotifications.permitted(context)){
   lastNotifMs=now;
   try{
    android.app.Notification n=BackupNotifications.buildLanRunningNotification(context,
     Tr.t(context,"Syncing with PC: ")+title,Tr.t(context,text),LanFolderSync.done,LanFolderSync.todo,
     WorkManager.getInstance(context).createCancelPendingIntent(getId()));
    context.getSystemService(android.app.NotificationManager.class).notify(0x2A11,n);
   }catch(Exception ignored){}
  }
 }

 @NonNull @Override public Result doWork(){
  Context context=getApplicationContext();
  Data input=getInputData();
  boolean manual=input.getBoolean("manual",false),triggered=FolderChangeWork.triggered(input);
  synchronized(LanWorker.class){
   BackupCancellation.bind(this::isStopped);
   try{
    LanPairs pairs=LanPairs.open(context);
    // Accept manual requests already persisted by earlier versions.
    String[] ids=input.getStringArray("pairs");
    if(ids==null)ids=new String[]{input.getString("pair")};
    boolean retry=false,failed=false;
    for(String id:ids){
     BackupCancellation.check();
     LanPairs.Pair pair=pairs.get(id);
     if(pair==null||!pair.ready()||(!manual&&!triggered&&pair.autoMinutes<=0))continue;
     FolderChangeWork.Target target=FolderChangeWork.lan(pair);
     if(triggered&&!FolderChangedReceiver.hasGrant(context.getContentResolver(),pair.tree,
      LanFolderSync.Mode.from(pair.mode)!=LanFolderSync.Mode.SEND_ONLY))return Result.failure();
     long start=FolderChangeWork.begin(context,target,input);
     if(start<0)continue;
     LanRunner.Outcome outcome=LanRunner.Outcome.TERMINAL;
     try{
      promote();show(context,pair.name,"Starting…");
      outcome=LanRunner.run(context,pairs,pair,label->show(context,pair.name,label),getRunAttemptCount());
     }finally{
      if(!isStopped())FolderChangeWork.finish(context,target,start,outcome==LanRunner.Outcome.SUCCESS);
     }
     retry|=outcome==LanRunner.Outcome.RETRYABLE;
     failed|=outcome==LanRunner.Outcome.TERMINAL;
    }
    return retry?Result.retry():failed?Result.failure():Result.success();
   }catch(Exception error){
    return !isStopped()&&LanRunner.retryable(error,getRunAttemptCount())?Result.retry():Result.failure();
   }finally{BackupCancellation.clear();}
  }
 }
}
