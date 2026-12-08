package com.aly.sahlsync;

import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.UriPermission;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.net.URI;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import org.json.JSONArray;
import org.json.JSONObject;

public final class FolderChangedReceiver extends BroadcastReceiver {
 static final String ACTION="com.sahl.sync.ACTION_FOLDER_CHANGED";
 private static final ExecutorService IO=Executors.newSingleThreadExecutor();

 @Override public void onReceive(Context context,Intent intent){
  if(intent==null||!ACTION.equals(intent.getAction()))return;
  Tree tree;
  try{tree=Tree.fromAndroid(intent.getStringExtra("folder_uri"));}
  catch(RuntimeException malformed){return;}
  if(tree==null)return;
  PendingResult result=goAsync();
  Context app=context.getApplicationContext();
  IO.execute(()->{
   try{enqueueMatches(app,tree);}
   catch(Exception e){android.util.Log.w("SahlSync","Could not queue a folder change.",e);}
   finally{result.finish();}
  });
 }

 private static void enqueueMatches(Context context,Tree changed)throws Exception{
  synchronized(FolderChangeWork.class){
   ContentResolver resolver=context.getContentResolver();
   java.util.List<androidx.work.Operation> queued=new java.util.ArrayList<>();
   JSONArray cloud=Store.pairs(context);
   for(int i=0;i<cloud.length();i++){
    JSONObject row=cloud.getJSONObject(i);
    SyncPair pair=SyncPair.fromJson(row);
    if(row.optBoolean("enabled",true)&&!pair.remote.isEmpty()&&matchesGrant(resolver,changed,pair.local,pair.direction!=SyncDirection.UPLOAD))
     queued.add(FolderChangeWork.changed(context,FolderChangeWork.cloud(row)));
   }
   for(LanPairs.Pair pair:LanPairs.open(context).list()){
    if(pair.ready()&&matchesGrant(resolver,changed,pair.tree,LanFolderSync.Mode.from(pair.mode)!=LanFolderSync.Mode.SEND_ONLY))
     queued.add(FolderChangeWork.changed(context,FolderChangeWork.lan(pair)));
   }
   // goAsync keeps the process alive until WorkManager has committed the requests.
   long deadline=android.os.SystemClock.elapsedRealtime()+5000;
   for(androidx.work.Operation operation:queued){
    long remaining=Math.max(0,deadline-android.os.SystemClock.elapsedRealtime());
    operation.getResult().get(remaining,java.util.concurrent.TimeUnit.MILLISECONDS);
   }
  }
 }

 static boolean hasGrant(ContentResolver resolver,String saved,boolean write){
  return matchesGrant(resolver,Tree.fromAndroid(saved),saved,write);
 }

 private static boolean matchesGrant(ContentResolver resolver,Tree changed,String saved,boolean write){
  if(changed==null||!changed.equals(Tree.fromAndroid(saved)))return false;
  try{
   for(UriPermission grant:resolver.getPersistedUriPermissions()){
    if(grant.isReadPermission()&&(!write||grant.isWritePermission())&&changed.equals(Tree.fromAndroid(grant.getUri().toString())))
     return true;
   }
  }catch(SecurityException unavailable){return false;}
  return false;
 }

 static final class Tree {
  final String authority,id;
  private Tree(String authority,String id){this.authority=authority;this.id=id;}

  static Tree parse(String value){
   if(value==null)return null;
   try{
    URI uri=new URI(value);
    String path=uri.getRawPath();
    if(!"content".equals(uri.getScheme())||uri.getRawAuthority()==null||!uri.getRawAuthority().matches("[A-Za-z0-9_.-]+")
     ||uri.getPort()!=-1||uri.getRawQuery()!=null||uri.getRawFragment()!=null
     ||path==null||!path.matches("/tree/[^/]+"))return null;
    String id=uri.getPath().substring("/tree/".length());
    if(id.isEmpty()||id.indexOf(0)>=0||id.indexOf(0xfffd)>=0)return null;
    return new Tree(uri.getRawAuthority(),id);
   }catch(java.net.URISyntaxException malformed){return null;}
  }

  static Tree fromAndroid(String value){
   Tree tree=parse(value);
   if(tree==null)return null;
   try{
    Uri uri=Uri.parse(value);
    return DocumentsContract.isTreeUri(uri)&&tree.id.equals(DocumentsContract.getTreeDocumentId(uri))?tree:null;
   }catch(IllegalArgumentException malformed){return null;}
  }

  @Override public boolean equals(Object other){
   if(!(other instanceof Tree))return false;
   Tree tree=(Tree)other;
   return authority.equals(tree.authority)&&id.equals(tree.id);
  }
  @Override public int hashCode(){return java.util.Objects.hash(authority,id);}
 }
}
