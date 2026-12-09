package com.aly.sahlsync;

import android.content.*;
import androidx.annotation.NonNull;
import androidx.work.*;
import org.json.JSONArray;

/** Boot only queues ordinary work; it never starts a foreground service. */
public final class BootRecoveryReceiver extends BroadcastReceiver {
 @Override public void onReceive(Context context,Intent intent){
  if(intent==null||(!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())&&!Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())))return;
  PendingResult pending=goAsync();
  try{
   Operation operation=WorkManager.getInstance(context.getApplicationContext()).enqueueUniqueWork("boot-reconciliation",
    ExistingWorkPolicy.KEEP,new OneTimeWorkRequest.Builder(ReconcileWorker.class).build());
   operation.getResult().addListener(pending::finish,Runnable::run);
  }catch(RuntimeException error){
   android.util.Log.w("SahlSync","Could not queue boot reconciliation",error);pending.finish();
  }
 }

 /** Durable reconciliation survives the broadcast's short execution window. */
 public static final class ReconcileWorker extends Worker {
  public ReconcileWorker(@NonNull Context context,@NonNull WorkerParameters parameters){super(context,parameters);}
  @NonNull @Override public Result doWork(){
   Context app=getApplicationContext();boolean failed=false;
   try{UpdateCheckReceiver.rearm(app);}catch(Exception error){failed=true;android.util.Log.w("SahlSync","Could not re-arm update checks",error);}
   try{
    JSONArray pairs=Store.pairs(app);
    for(int i=0;i<pairs.length();i++)try{BackupSchedule.reconcile(app,pairs.getJSONObject(i));}
     catch(Exception error){failed=true;android.util.Log.w("SahlSync","Could not restore cloud schedule",error);}
   }catch(Exception error){failed=true;android.util.Log.w("SahlSync","Could not read cloud schedules",error);}
   try{for(LanPairs.Pair pair:LanPairs.open(app).list())LanWorker.schedule(app,pair);}
    catch(Exception error){failed=true;android.util.Log.w("SahlSync","Could not restore LAN schedules",error);}
   return failed?(getRunAttemptCount()<3?Result.retry():Result.failure()):Result.success();
  }
 }
}
