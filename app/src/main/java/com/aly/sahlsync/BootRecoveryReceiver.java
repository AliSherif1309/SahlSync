package com.aly.sahlsync;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import org.json.JSONArray;
import org.json.JSONObject;

/** Reconcile persisted schedules after reboot or application replacement. */
public final class BootRecoveryReceiver extends BroadcastReceiver {
 @Override public void onReceive(Context context,Intent intent){
  if(intent==null||(!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())
   &&!Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())))return;
  PendingResult pending=goAsync();
  Context app=context.getApplicationContext();
  new Thread(()->{
   try{
    UpdateCheckReceiver.schedule(app,true);
    JSONArray pairs=Store.pairs(app);
    for(int i=0;i<pairs.length();i++){
     try{
      JSONObject pair=pairs.getJSONObject(i);
      if(pair.optBoolean("enabled",true))BackupSchedule.restore(app,pair);
     }catch(Exception error){android.util.Log.w("SahlSync","Could not restore a cloud schedule",error);}
    }
    for(LanPairs.Pair pair:LanPairs.open(app).list()){
     try{LanWorker.schedule(app,pair);}
     catch(Exception error){android.util.Log.w("SahlSync","Could not restore a Wi-Fi schedule",error);}
    }
   }catch(Exception error){android.util.Log.w("SahlSync","Could not reconcile schedules",error);}
   finally{pending.finish();}
  },"sahl-boot-recovery").start();
 }
}
