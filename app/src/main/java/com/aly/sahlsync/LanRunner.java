package com.aly.sahlsync;

import android.content.Context;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.PowerManager;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.net.ssl.SSLHandshakeException;

/** Runs one Wi-Fi folder pair. Shared by the screen and the background worker. */
final class LanRunner {
 static String archiveKey(LanPairs.Pair item,LanPeer peer){
  return archiveKey(item,peer.identity);
 }

 static String archiveKey(LanPairs.Pair item,String identity){
  if(item.legacyArchive)return identity;
  return item.archiveKey.isEmpty()?item.id:item.archiveKey;
 }

 /** Syncs and records the result on the pair. Reconnects in-place if the PC drops or changes address. */
 /** What is running right now (manual or automatic), so any open screen can show it. */
 static volatile boolean busy;
 static volatile String live="";

 enum Outcome { SUCCESS, PARTIAL, RETRYABLE, TERMINAL }

 static boolean retryable(Exception error,int attempt){
  if(attempt>=BackupRetry.MAX_RETRIES||error instanceof SSLHandshakeException||error instanceof SecurityException||error instanceof IllegalArgumentException)return false;
  if(error instanceof LanPeer.HttpError){
   int status=((LanPeer.HttpError)error).status;
   return status==429||status>=500&&status<=599;
  }
  return BackupRetry.connectionFailure(error);
 }

 @SuppressWarnings("deprecation")
 private static AutoCloseable acquireLocks(Context context){
  PowerManager.WakeLock wakeLock=null;
  WifiManager.WifiLock wifiLock=null;
  Context app=context.getApplicationContext();
  try{
   PowerManager pm=app.getSystemService(PowerManager.class);
   if(pm!=null){
    wakeLock=pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"SahlSync:LanSync");
    wakeLock.setReferenceCounted(false);
    wakeLock.acquire(60L*60L*1000L);
   }
  }catch(Throwable ignored){wakeLock=null;}
  try{
   WifiManager wm=app.getSystemService(WifiManager.class);
   if(wm!=null){
    int mode=Build.VERSION.SDK_INT>=29?WifiManager.WIFI_MODE_FULL_LOW_LATENCY:WifiManager.WIFI_MODE_FULL_HIGH_PERF;
    wifiLock=wm.createWifiLock(mode,"SahlSync:LanSync");
    wifiLock.setReferenceCounted(false);
    wifiLock.acquire();
   }
  }catch(Throwable ignored){wifiLock=null;}
  PowerManager.WakeLock wl=wakeLock;
  WifiManager.WifiLock wfl=wifiLock;
  return ()->{
   try{if(wfl!=null&&wfl.isHeld())wfl.release();}catch(Throwable ignored){}
   try{if(wl!=null&&wl.isHeld())wl.release();}catch(Throwable ignored){}
  };
 }

 static Outcome run(Context context,LanPairs pairs,LanPairs.Pair item,Consumer<String> report,int attempt){
  busy=true;live=item.name+"\n"+Tr.t(context,"Starting…");
  AtomicReference<String> persistedCode=new AtomicReference<>(item.code);
  Consumer<String> progress=label->{live=item.name+"\n"+Tr.t(context,label);report.accept(label);};
  Outcome outcome;
  try(AutoCloseable ignored=acquireLocks(context)){
   boolean complete=sync(context,pairs,item,persistedCode,progress);
   BackupCancellation.check();
   outcome=complete?Outcome.SUCCESS:Outcome.PARTIAL;
   if(complete){
    item.lastCompleted=System.currentTimeMillis();
    Store.markSyncSuccessful(context,item.lastCompleted);
   }
  }catch(Exception error){
   outcome=retryable(error,attempt)?Outcome.RETRYABLE:Outcome.TERMINAL;
   if(error instanceof SSLHandshakeException){
    item.result="Could not verify the PC identity. Pair again with the QR code.";
   }else if(BackupRetry.connectionFailure(error)||error instanceof java.net.SocketException||error instanceof java.net.SocketTimeoutException){
    item.result="Could not reach the PC. Make sure Sahl Sync for PC is sharing and both are on the same Wi-Fi.";
   }else{
    item.result=error.getMessage();
    if(item.result==null||item.result.isEmpty())item.result="Wi-Fi sync could not finish.";
   }
   if(outcome==Outcome.RETRYABLE)item.result+=" Automatic retry queued.";
  }finally{busy=false;live="";}
  try{pairs.recordResult(item,persistedCode.get());}catch(Exception ignored){/* The screen shows the in-memory result. */}
  return outcome;
 }

 private static boolean sync(Context context,LanPairs pairs,LanPairs.Pair item,AtomicReference<String> persistedCode,Consumer<String> progress)throws Exception{
  LanPeer peer=new LanPeer(item.code)
   .onStatus(progress)
   .onEndpointChanged(found->{
    item.code=found;
    try{
     if(pairs.updateCode(item,persistedCode.get(),found))persistedCode.set(found);
    }catch(Exception ignored){}
   });
  LanFolderSync sync=new LanFolderSync(context,peer,LanFolderSync.Mode.from(item.mode),archiveKey(item,peer),progress)
   .deletions(item.deletions);
  item.result=sync.run(Uri.parse(item.tree));
  return sync.complete;
 }
}
