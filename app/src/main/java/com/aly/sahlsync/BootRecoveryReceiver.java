package com.aly.sahlsync;

import android.content.*;
import org.json.JSONArray;

/** Reconcile persisted work only; boot never starts a foreground service. */
public final class BootRecoveryReceiver extends BroadcastReceiver {
 @Override public void onReceive(Context context,Intent intent){
  if(intent==null||(!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())&&!Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())))return;
  PendingResult pending=goAsync();Context app=context.getApplicationContext();
  new Thread(()->{
   try{
    try{UpdateCheckReceiver.rearm(app);}catch(Exception error){android.util.Log.w("SahlSync","Could not re-arm update checks",error);}
    try{
     JSONArray pairs=Store.pairs(app);
     for(int i=0;i<pairs.length();i++)try{BackupSchedule.reconcile(app,pairs.getJSONObject(i));}
      catch(Exception error){android.util.Log.w("SahlSync","Could not restore cloud schedule",error);}
    }catch(Exception error){android.util.Log.w("SahlSync","Could not read cloud schedules",error);}
    try{for(LanPairs.Pair pair:LanPairs.open(app).list())LanWorker.schedule(app,pair);}
     catch(Exception error){android.util.Log.w("SahlSync","Could not restore LAN schedules",error);}
   }finally{pending.finish();}
  },"sahl-boot-recovery").start();
 }
}
