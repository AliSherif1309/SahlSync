package com.aly.sahlsync;

import android.content.*;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.documentfile.provider.DocumentFile;
import androidx.work.*;
import com.microsoft.identity.client.exception.*;
import org.json.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

public final class BackupWorker extends Worker {
 private int uploaded,downloaded,deleted,unchanged,excluded,conflicts,filesChecked;
 private int lastReportedUploaded=-1,lastReportedDownloaded=-1,lastReportedConflicts=-1;
 private String current="Connecting";
 private String stage="Scanning";
 private String folderName="Sahl Sync";
 private SyncProvider provider=SyncProvider.ONEDRIVE;
 private int foregroundNotifId;
 private boolean foregroundActive;
 private long lastProgressMs,lastNotifMs,lastSpeedMs,lastSpeedBytes;
 private long bytesPerSec;
 private void progress(){progress(0,0,false);}
 private void progress(long accepted,long total,boolean resumed){
  long now=System.currentTimeMillis();
  boolean countChanged=uploaded!=lastReportedUploaded||downloaded!=lastReportedDownloaded||conflicts!=lastReportedConflicts;
  if(total>0){
   if(lastSpeedMs==0||accepted<lastSpeedBytes){lastSpeedMs=now;lastSpeedBytes=accepted;bytesPerSec=0;}
   else if(now-lastSpeedMs>=500){
    bytesPerSec=Math.max(0,(accepted-lastSpeedBytes)*1000L/(now-lastSpeedMs));
    lastSpeedMs=now;lastSpeedBytes=accepted;
   }
  }else{
   bytesPerSec=0;lastSpeedMs=0;lastSpeedBytes=0;
  }
  if(!countChanged&&now-lastProgressMs<250&&!(total>0&&accepted>=total))return;
  lastProgressMs=now;
  lastReportedUploaded=uploaded;lastReportedDownloaded=downloaded;lastReportedConflicts=conflicts;
  String shortName=current.length()>500?current.substring(0,500)+"...":current;
  setProgressAsync(new Data.Builder()
   .putString("file",shortName)
   .putString("stage",stage)
   .putInt("filesChecked",filesChecked).putInt("uploaded",uploaded).putInt("downloaded",downloaded)
   .putInt("unchanged",unchanged).putInt("conflicts",conflicts)
   .putLong("acceptedBytes",accepted).putLong("totalBytes",total).putLong("bytesPerSec",bytesPerSec)
   .putBoolean("resumed",resumed).build());
  if(foregroundActive&&now-lastNotifMs>=1000){
   lastNotifMs=now;
   Context c=getApplicationContext();
   int pct=total>0?(int)Math.min(100,accepted*100L/total):-1;
   String base=shortName;
   int slash=Math.max(base.lastIndexOf('/'),base.lastIndexOf('\\'));
   if(slash>=0&&slash<base.length()-1)base=base.substring(slash+1);
   String detail=base+" · "+(uploaded+downloaded)+" synced";
   if(total>0){
    detail=String.format(java.util.Locale.ROOT,"%.1f / %.1f MiB · %s",accepted/1048576.0,total/1048576.0,base);
   }
   BackupNotifications.updateRunningProgress(c,foregroundNotifId,folderName,detail,pct,
    WorkManager.getInstance(c).createCancelPendingIntent(getId()));
  }
 }
 public BackupWorker(@NonNull Context c,@NonNull WorkerParameters p){super(c,p);}
 static Constraints constraints(JSONObject pair){return new Constraints.Builder().setRequiredNetworkType(pair.optBoolean("unmetered",true)?NetworkType.UNMETERED:NetworkType.CONNECTED).setRequiresCharging(pair.optBoolean("charging",false)).setRequiresBatteryNotLow(true).build();}
 static Constraints manualConstraints(JSONObject pair){return new Constraints.Builder().setRequiredNetworkType(pair.optBoolean("unmetered",true)?NetworkType.UNMETERED:NetworkType.CONNECTED).build();}
 static String retryTag(String id){return "cloud-retry-"+id;}

 static void cancelPairWork(Context context,String id)throws Exception{
  WorkManager manager=WorkManager.getInstance(context);
  manager.cancelUniqueWork("manual-"+id).getResult().get();
  for(Operation operation:BackupSchedule.cancel(context,id))operation.getResult().get();
  manager.cancelAllWorkByTag(FolderChangeWork.tag(id,false)).getResult().get();
  manager.cancelAllWorkByTag(retryTag(id)).getResult().get();
 }

 static void enqueue(Context c,JSONObject pair,boolean periodic){
  String id=pair.optString("id");Data data=new Data.Builder().putString("pair",id).putBoolean("legacyDaily",periodic).build();
  WorkManager wm=WorkManager.getInstance(c);
  if(periodic)wm.enqueueUniquePeriodicWork("scheduled-"+id,ExistingPeriodicWorkPolicy.UPDATE,new PeriodicWorkRequest.Builder(BackupWorker.class,24,TimeUnit.HOURS).setInputData(data).setConstraints(constraints(pair)).build());
  else synchronized(FolderChangeWork.class){
   wm.cancelAllWorkByTag(retryTag(id));
   wm.enqueueUniqueWork("manual-"+id,ExistingWorkPolicy.KEEP,new OneTimeWorkRequest.Builder(BackupWorker.class)
    .setInputData(data).setConstraints(manualConstraints(pair)).setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build());
  }
 }
 @NonNull @Override public ForegroundInfo getForegroundInfo(){
  return BackupNotifications.running(getApplicationContext(),0x40000000|(getId().hashCode()&0x3fffffff),folderName);
 }
 @NonNull @Override public Result doWork(){
  Context c=getApplicationContext();
  // A process-wide lock also serializes manual and periodic requests for different pairs.
  synchronized(BackupWorker.class){
   BackupCancellation.bind(this::isStopped);
   JSONObject pair=null;
   FolderChangeWork.Target target=null;
   long startedGeneration=-1;
   boolean successful=false;
   try{
    BackupCancellation.check();progress();
    synchronized(BackupSchedule.class){
     pair=Store.pair(c,getInputData().getString("pair"));
     if(!pair.optBoolean("enabled",true))return Result.success();
     String generation=getInputData().getString("scheduleGeneration");
     if(generation!=null){
      if(!generation.equals(pair.optString("scheduleGeneration")))return Result.success();
      int days=pair.optInt("scheduleDays");
      if(attempt()==0&&days!=0){
       long after=Math.max(System.currentTimeMillis(),getInputData().getLong("scheduleDue",0));
       long next=BackupSchedule.next(java.time.Instant.ofEpochMilli(after),java.time.ZoneId.systemDefault(),
        pair.getInt("scheduleHour"),pair.getInt("scheduleMinute"),days);
       BackupSchedule.enqueue(c,pair,next).getResult().get();
      }else if(attempt()==0&&pair.optLong("scheduleInterval")>0){
       BackupSchedule.enqueue(c,pair,System.currentTimeMillis()+pair.getLong("scheduleInterval")).getResult().get();
      }
      if(attempt()==0)Store.history(c,pair.optString("id"),"Scheduled backup started.");
     }else if(getInputData().getBoolean("legacyDaily",false)&&!pair.optBoolean("daily"))return Result.success();
    }
    SyncPair syncPair=SyncPair.fromJson(pair);
    provider=syncPair.provider;
    target=FolderChangeWork.cloud(pair);
    startedGeneration=FolderChangeWork.begin(c,target,getInputData());
    if(startedGeneration<0)return Result.success();
    folderName=syncPair.name.isEmpty()?"Sahl Sync":syncPair.name;
    notifyEnabled=syncPair.notify;
    startManualForeground(c);
    BackupCancellation.check();
    CloudDrive drive=openDrive(c,syncPair);
    Uri tree=Uri.parse(syncPair.local);
    if(FolderChangeWork.triggered(getInputData())&&!FolderChangedReceiver.hasGrant(c.getContentResolver(),syncPair.local,syncPair.direction!=SyncDirection.UPLOAD))
     throw new SecurityException("Local folder permission is unavailable; select it again");
    DocumentFile local=DocumentFile.fromTreeUri(c,tree);
    if(local==null||!local.isDirectory()||!local.canRead())throw new IOException("Local folder permission is unavailable; select it again");
    FolderSync sync=new FolderSync(c,drive,syncPair,this::reportFolderProgress);
    sync.run(tree);
    reportFolderProgress(sync,current);
    String counts=filesChecked+" files checked, "+(uploaded+downloaded)+" synced ("+uploaded+" uploaded, "
     +downloaded+" downloaded), "+(deleted>0?deleted+" deleted, ":"")+unchanged+" unchanged";
    BackupCancellation.check();
    Store.history(c,getInputData().getString("pair"),(getInputData().getString("scheduleGeneration")!=null?"Scheduled backup finished: ":"Backup finished: ")+counts+", "+excluded+" excluded, "+conflicts+" conflicts.");
    notifyResult(counts+", "+conflicts+" conflicts.");
    if(conflicts==0){
     successful=true;
     Store.markSyncSuccessful(c,System.currentTimeMillis());
     return Result.success(new Data.Builder().putString("summary","Completed: "+counts).build());
    }
    return Result.failure(new Data.Builder().putString("summary",counts+", "+conflicts+" conflicts. See Backup activity.").build());
   }catch(CloudDrive.HttpError e){
    if(isStopped())return Result.failure();
    Store.history(c,getInputData().getString("pair"),current+": "+(e.retryable&&attempt()<BackupRetry.MAX_RETRIES?"Cloud service is busy. Automatic retry queued.":e.getMessage()+". Check connection, sign-in, quota and destination access; then tap Back up now to retry."));
    if(e.retryable&&attempt()<BackupRetry.MAX_RETRIES){
     long delay=BackupRetry.retryAfterMillis(e.retryAfter,System.currentTimeMillis());
     if(delay<=0||pair==null)return Result.retry();
     try{
      deferRetry(c,pair,delay);
      return Result.success(new Data.Builder().putString("summary","Cloud service is busy. Automatic retry queued.").build());
     }catch(Exception enqueueFailed){return Result.retry();}
    }
    notifyResult("Could not finish. Open Backup activity to see details.");
    return Result.failure();
   }catch(CloudDrive.ConnectionInterrupted e){
    boolean retry=!isStopped()&&attempt()<BackupRetry.MAX_RETRIES;
    Store.history(c,getInputData().getString("pair"),current+": "+(retry
     ?"Upload interrupted. Automatic retry queued."
     :"Upload interrupted. Tap Back up now to retry."));
    if(retry)return Result.retry();
    notifyResult("Upload interrupted. Open Backup activity to retry.");
    return Result.failure();
   }catch(CloudDrive.AuthRequired|MsalUiRequiredException|Auth.SignInRequired e){
    return signInRequired(c);
   }catch(MsalException e){
    String code=e.getErrorCode();
    String diagnostic=code!=null&&code.matches("[a-zA-Z0-9_]{1,48}")?" ("+code+")":"";
    if(BackupRetry.transientAuthCode(code)||BackupRetry.connectionFailure(e))
     return retryConnection(c,"OneDrive connection unavailable"+diagnostic+".");
    if(isStopped())return Result.failure();
    Store.history(c,getInputData().getString("pair"),"OneDrive connection failed"+diagnostic+".");
    notifyResult("Could not connect to OneDrive. See Backup activity.");
    return Result.failure();
   }catch(Exception e){
    if(BackupRetry.connectionFailure(e))
     return retryConnection(c,"Network interrupted while checking or uploading "+current+".");
    Store.history(c,getInputData().getString("pair"),isStopped()?"Backup stopped ("+stopReasonLabel()+"); completed uploads are kept.":current+": stopped after "+uploaded+" uploads. "+failureHint(e)+" Tap Back up now to retry; completed files are kept.");
    notifyResult("Could not finish. Open Backup activity to see details.");
    return Result.failure();
   }finally{
    try{
     if(target!=null&&startedGeneration>=0&&!isStopped())FolderChangeWork.finish(c,target,startedGeneration,successful);
    }finally{BackupCancellation.clear();}
   }
  }
 }
 private void reportFolderProgress(FolderSync sync,String path){
  current=path;
  stage=sync.stage;
  filesChecked=sync.filesChecked;
  uploaded=sync.uploaded;
  downloaded=sync.downloaded;
  deleted=sync.deleted;
  unchanged=sync.unchanged;
  excluded=sync.excluded;
  conflicts=sync.conflicts;
  progress();
 }

 private int attempt(){return getRunAttemptCount()+getInputData().getInt("priorAttempts",0);}

 private void deferRetry(Context context,JSONObject pair,long delay)throws Exception{
  BackupCancellation.check();
  String tag=retryTag(pair.getString("id"));
  Data input=new Data.Builder().putAll(getInputData()).putInt("priorAttempts",attempt()+1).build();
  Constraints requestConstraints=isScheduled()||FolderChangeWork.triggered(input)?constraints(pair):manualConstraints(pair);
  OneTimeWorkRequest.Builder request=new OneTimeWorkRequest.Builder(BackupWorker.class)
   .setInputData(input).setConstraints(requestConstraints).setInitialDelay(delay,TimeUnit.MILLISECONDS).addTag(tag);
  if(isScheduled())request.addTag(BackupSchedule.tag(pair.getString("id")));
  else if(FolderChangeWork.triggered(input))request.addTag(FolderChangeWork.tag(pair.getString("id"),false));
  WorkManager.getInstance(context).enqueueUniqueWork(tag+"-"+getId(),ExistingWorkPolicy.KEEP,request.build()).getResult().get();
 }

 private Result signInRequired(Context context){
  if(isStopped())return Result.failure();
  String account=provider==SyncProvider.GOOGLE_DRIVE?"Google":"Microsoft";
  Store.history(context,getInputData().getString("pair"),account+" sign-in required. Check your "+provider.displayName+" account in Sahl Sync.");
  notifyResult(account+" sign-in required. Open Sahl Sync to check your account.");
  return Result.failure(new Data.Builder().putString("summary",account+" sign-in required. Connect this account and retry.").build());
 }

 private Result retryConnection(Context context,String reason){
  if(isStopped())return Result.failure();
  boolean retry=attempt()<BackupRetry.MAX_RETRIES;
  Store.history(context,getInputData().getString("pair"),reason
   +(retry?" Automatic retry queued.":" Retry limit reached. Check your connection and try again."));
  if(retry)return Result.retry();
  notifyResult("Network unavailable after retries. See Backup activity.");
  return Result.failure();
 }

 private boolean isScheduled(){
  Data input=getInputData();
  return input.getString("scheduleGeneration")!=null||input.getBoolean("legacyDaily",false);
 }

 private void startManualForeground(Context context)throws InterruptedException,ExecutionException{
  foregroundNotifId=0x40000000|(getId().hashCode()&0x3fffffff);
  try{
   setForegroundAsync(BackupNotifications.running(context,foregroundNotifId,folderName)).get();
   foregroundActive=true;
  }catch(ExecutionException error){
   // A constrained or retried job can start after the app has already gone into the background.
   // If Android declines foreground promotion, keep the scheduled work and its retry checkpoints.
   Throwable cause=error.getCause();
   if(!(cause instanceof IllegalStateException)&&!(cause instanceof SecurityException))throw error;
   android.util.Log.w("SahlSync","Android declined foreground promotion for backup.");
  }catch(IllegalStateException|SecurityException error){
   android.util.Log.w("SahlSync","Android declined foreground promotion for backup.");
  }
 }

 private boolean notifyEnabled=true;
 private void notifyResult(String summary){
  if(isStopped()||!notifyEnabled)return;
  BackupNotifications.finished(getApplicationContext(),getInputData().getString("pair"),folderName,isScheduled(),summary);
 }

 private CloudDrive openDrive(Context c,SyncPair pair)throws Exception{
  if(pair.provider==SyncProvider.GOOGLE_DRIVE)
   return new GoogleDriveDrive(c,pair.account,pair.id,this::progress);
  Graph graph=Auth.graph(Auth.open(c),pair.account);
  graph.enableResumableUploads(c,pair.id,this::progress);
  return new OneDriveDrive(graph);
 }

 private static String failureHint(Exception e){
  if(e instanceof IllegalArgumentException)return "Check unsupported file names.";
  String msg=e.getMessage();
  if((e instanceof IOException||e instanceof SecurityException)&&msg!=null&&!msg.trim().isEmpty()&&!msg.contains("http")){
   return msg.endsWith(".")?msg:msg+".";
  }
  return "Check folder access, free storage and the "+BackupRules.MAX_FILE_MIB+" MiB file limit.";
 }

 @Override public void onStopped(){
  super.onStopped();
  if(android.os.Build.VERSION.SDK_INT>=31&&getStopReason()==WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT){
   Context context=getApplicationContext();
   Store.history(context,getInputData().getString("pair"),context.getString(R.string.backup_fgs_timeout));
  }
 }

 private String stopReasonLabel(){
  if(android.os.Build.VERSION.SDK_INT<31)return "interrupted";
  switch(getStopReason()){
   case WorkInfo.STOP_REASON_CANCELLED_BY_APP: return "cancelled";
   case WorkInfo.STOP_REASON_USER: return "stopped by user/system";
   case WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT: return getApplicationContext().getString(R.string.backup_fgs_timeout);
   case WorkInfo.STOP_REASON_TIMEOUT: return "time limit";
   case WorkInfo.STOP_REASON_PREEMPT: return "preempted";
   case WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY: return "network changed";
   case WorkInfo.STOP_REASON_CONSTRAINT_BATTERY_NOT_LOW: return "low battery";
   case WorkInfo.STOP_REASON_CONSTRAINT_CHARGING: return "unplugged";
   case WorkInfo.STOP_REASON_BACKGROUND_RESTRICTION: return "background restricted";
   case WorkInfo.STOP_REASON_APP_STANDBY: return "app standby";
   case WorkInfo.STOP_REASON_QUOTA: return "execution quota";
   default: return "reason "+getStopReason();
  }
 }
}