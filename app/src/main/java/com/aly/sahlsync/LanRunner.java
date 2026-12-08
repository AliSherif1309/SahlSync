package com.aly.sahlsync;

import android.content.Context;
import android.net.Uri;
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

 /** Syncs and records the result on the pair. If the PC moved to a new address, finds it on Wi-Fi first. */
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

 static Outcome run(Context context,LanPairs pairs,LanPairs.Pair item,Consumer<String> report,int attempt){
  busy=true;live=item.name+"\n"+Tr.t(context,"Starting…");
  String originalCode=item.code;
  Consumer<String> progress=label->{live=item.name+"\n"+Tr.t(context,label);report.accept(label);};
  Outcome outcome;
  try{
   boolean complete;
   try{
    complete=sync(context,item,progress);
   }catch(java.net.ConnectException|java.net.SocketTimeoutException|java.net.NoRouteToHostException unreachable){
    BackupCancellation.check();
    progress.accept("Looking for your PC on Wi-Fi…");
    String found=LanPeer.discover(item.code);
    if(found==null||found.equals(item.code))throw unreachable;
    item.code=found;
    complete=sync(context,item,progress);
   }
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
   }else if(error instanceof java.net.SocketException||error instanceof java.net.SocketTimeoutException){
    item.result="Could not reach the PC. Make sure Sahl Sync for PC is sharing and both are on the same Wi-Fi.";
   }else{
    item.result=error.getMessage();
    if(item.result==null||item.result.isEmpty())item.result="Wi-Fi sync could not finish.";
   }
   if(outcome==Outcome.RETRYABLE)item.result+=" Automatic retry queued.";
  }finally{busy=false;live="";}
  try{pairs.recordResult(item,originalCode);}catch(Exception ignored){/* The screen shows the in-memory result. */}
  return outcome;
 }

 private static boolean sync(Context context,LanPairs.Pair item,Consumer<String> progress)throws Exception{
  LanPeer peer=new LanPeer(item.code);
  LanFolderSync sync=new LanFolderSync(context,peer,LanFolderSync.Mode.from(item.mode),archiveKey(item,peer),progress)
   .deletions(item.deletions);
  item.result=sync.run(Uri.parse(item.tree));
  return sync.complete;
 }
}
