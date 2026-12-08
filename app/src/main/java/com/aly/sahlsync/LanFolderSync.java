package com.aly.sahlsync;

import android.content.Context;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.database.Cursor;
import androidx.documentfile.provider.DocumentFile;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Consumer;

final class LanFolderSync {
 private static final int MAX_ITEMS=100000;
 private final Context context;
 private final LanPeer peer;
 private final Mode mode;
 private final String archiveKey;
 private LanVersions versions;
 private final Map<String,LocalFile> phoneFiles=new TreeMap<>();
 private final Map<String,String> names=new HashMap<>();
 private final Consumer<String> progress;
 private int visited,skipped,deleted;
 boolean complete;
 /** Live position for the progress bar: files done / files to check. */
 static volatile int done,todo;
 private long lastReport;
 private boolean syncDeletions=true;
 private Map<String,Store.LanFileState> priorState=Collections.emptyMap();
 private final Map<String,String> newLast=new HashMap<>(),newSig=new HashMap<>(),newHash=new HashMap<>();
 private final Map<String,Uri> dirs=new HashMap<>();
 private final Set<String> skippedPaths=new HashSet<>();

 LanFolderSync deletions(boolean enabled){syncDeletions=enabled;return this;}

 LanFolderSync(Context context,LanPeer peer,Mode mode,String archiveKey,Consumer<String> progress){
  this.context=context;
  this.peer=peer;
  this.mode=mode;
  this.archiveKey=archiveKey;
  this.progress=progress;
 }

 private static final class LocalFile {
  final Uri document;
  final String hash;
  final long modified;
  LocalFile(Uri document,String hash,long modified){this.document=document;this.hash=hash;this.modified=modified;}
 }

 String run(Uri uri)throws Exception{
  FolderSync.cleanCache(context.getCacheDir(),"lan-send-","lan-receive-");
  versions=new LanVersions(context,archiveKey,uri.toString());
  versions.prune();
  priorState=Store.lanState(context,archiveKey);
  DocumentFile folder=DocumentFile.fromTreeUri(context,uri);
  if(folder==null||!folder.isDirectory()||!folder.canRead()||(mode!=Mode.SEND_ONLY&&!FolderSync.writable(context.getContentResolver(),uri)))
   throw new IOException("Phone folder permission is unavailable. Choose it again.");
  done=0;todo=0;LanPeer.track("",0,0);
  progress.accept("Checking phone files…");
  scan(folder.getUri(),"",0);
  progress.accept("Checking PC files…");
  JSONObject inventory=peer.inventory(),pcFiles=inventory.getJSONObject("files");
  if(inventory.optInt("resume")==1)peer.enableResume(context.getCacheDir(),archiveKey+"\n"+uri);
  int remoteSkipped=inventory.getInt("skipped");
  org.json.JSONArray omitted=inventory.optJSONArray("skippedPaths");
  if(omitted!=null)for(int i=0;i<omitted.length();i++)skippedPaths.add(omitted.getString(i).toLowerCase(Locale.ROOT));
  if(pcFiles.length()>MAX_ITEMS)throw new IOException("PC folder has too many files.");
  Set<String> paths=new TreeSet<>(phoneFiles.keySet());
  Map<String,JSONObject> remoteFiles=new HashMap<>();
  for(Iterator<String> it=pcFiles.keys();it.hasNext();){
   String path=it.next();
   try{validate(path);}catch(IllegalArgumentException unsupported){skip(path);continue;}
   JSONObject entry=pcFiles.optJSONObject(path);
   if(entry==null||!entry.optString("hash").matches("[0-9a-f]{64}")||entry.optLong("size",-1)<0){skip(path);continue;}
   registerName(path);
   remoteFiles.put(path,entry);
   paths.add(path);
  }
  boolean inventoryComplete=inventoryComplete(skipped,remoteSkipped,inventory.optBoolean("incomplete",true));
  skipped+=remoteSkipped;
  if(!inventoryComplete)progress.accept("Folder scan incomplete. Deletions are paused for this sync.");
  if(paths.size()>MAX_ITEMS)throw new IOException("Combined folders have more than 100,000 files.");
  int sent=0,received=0,checked=0,unchanged=0,conflicts=0;
  List<String> examples=new ArrayList<>();
  todo=paths.size();
  if(!inventoryComplete)for(Map.Entry<String,Store.LanFileState> entry:priorState.entrySet())
   if(!entry.getValue().lastHash.isEmpty())newLast.put(entry.getKey(),entry.getValue().lastHash);
  for(String path:paths){
   BackupCancellation.check();
   done=checked;
   progress.accept(checked+" / "+paths.size()+" files checked · "+(sent+received)+" synced\n"+path);
   LocalFile phone=phoneFiles.get(path);
   JSONObject pc=remoteFiles.get(path);
   String local=phone==null?"":phone.hash,remote=pc==null?"":pc.getString("hash");
   try{
    Store.LanFileState prev=priorState.get(path);
    String last=prev==null?"":prev.lastHash;
    boolean pathSkipped=isSkipped(path);
    Action action=plan(mode,local,remote,phone==null?0:phone.modified,pc==null?0:pc.optLong("modified"),
     last,syncDeletions&&inventoryComplete,pathSkipped);
    if(!last.isEmpty())newLast.put(path,last);
    switch(action){
     case DELETE_PC: deletePc(path,remote,pc.getLong("size"));deleted++;newLast.remove(path);break;
     case DELETE_PHONE: deletePhone(path,phone);deleted++;newLast.remove(path);break;
     case UNCHANGED: unchanged++;newLast.put(path,local);break;
     case SKIP: if(!pathSkipped)skipped++;break;
     case SEND: upload(path,phone,remote,pc==null?0:pc.getLong("size"));sent++;newLast.put(path,phone.hash);break;
     case RECEIVE: download(folder.getUri(),path,local,remote,pc.getLong("size"));received++;newLast.put(path,remote);break;
     case CONFLICT: throw new LanPeer.Changed();
    }
   }catch(LanPeer.Changed conflict){
    conflicts++;
    if(examples.size()<5)examples.add(path);
   }
   checked++;
  }
  Map<String,Store.LanFileState> merged=new HashMap<>();
  Set<String> savePaths=new HashSet<>(newLast.keySet());
  savePaths.addAll(newSig.keySet());
  for(String p:savePaths){
   merged.put(p,new Store.LanFileState(newLast.get(p),newSig.get(p),newHash.get(p)));
  }
  BackupCancellation.check();
  Store.saveLanState(context,archiveKey,merged);
  String summary=checked+" files checked · "+(sent+received)+" synced ("+sent+" sent, "+received+" received"
   +(deleted>0?", "+deleted+" deleted":"")+")"
   +"\n"+unchanged+" unchanged · "+skipped+" skipped · "+conflicts+" conflicts";
  if(!inventoryComplete)summary+="\nFolder scan incomplete or PC app needs updating. Deletions were paused.";
  if(!examples.isEmpty())summary+="\nReview on both devices:\n"+String.join("\n",examples);
  complete=inventoryComplete&&conflicts==0;
  return summary;
 }

 enum Mode {
  SEND_ONLY("Phone to PC"), RECEIVE_ONLY("PC to phone"), TWO_WAY("Two-way (newest wins)");
  final String label;
  Mode(String label){this.label=label;}

  static Mode from(String name){
   for(Mode mode:values())if(mode.name().equals(name))return mode;
   return TWO_WAY;
  }
 }

 enum Action { UNCHANGED, SEND, RECEIVE, SKIP, CONFLICT, DELETE_PC, DELETE_PHONE }

 static Action action(Mode mode,String phone,String pc,long phoneModified,long pcModified){
  if(phone.equals(pc))return Action.UNCHANGED;
  if(pc.isEmpty())return mode==Mode.RECEIVE_ONLY?Action.SKIP:Action.SEND;
  if(phone.isEmpty())return mode==Mode.SEND_ONLY?Action.SKIP:Action.RECEIVE;
  if(phoneModified<=0||pcModified<=0||phoneModified==pcModified)return Action.CONFLICT;
  if(phoneModified>pcModified)return mode==Mode.RECEIVE_ONLY?Action.SKIP:Action.SEND;
  return mode==Mode.SEND_ONLY?Action.SKIP:Action.RECEIVE;
 }

 static Action plan(Mode mode,String phone,String pc,long phoneModified,long pcModified,String last,
  boolean allowDeletes,boolean pathSkipped){
  if(pathSkipped)return Action.SKIP;
  if(allowDeletes&&mode==Mode.TWO_WAY&&!last.isEmpty()){
   if(phone.isEmpty()&&pc.equals(last))return Action.DELETE_PC;
   if(pc.isEmpty()&&phone.equals(last))return Action.DELETE_PHONE;
  }
  return action(mode,phone,pc,phoneModified,pcModified);
 }

 static boolean inventoryComplete(int phoneSkipped,int pcSkipped,boolean pcIncomplete){
  return phoneSkipped==0&&pcSkipped==0&&!pcIncomplete;
 }

 private void skip(String path){
  skipped++;
  skippedPaths.add(path.toLowerCase(Locale.ROOT));
 }

 private boolean isSkipped(String path){
  if(skippedPaths.contains(""))return true;
  for(String key=path.toLowerCase(Locale.ROOT);;key=key.substring(0,key.lastIndexOf('/'))){
   if(skippedPaths.contains(key))return true;
   if(!key.contains("/"))return false;
  }
 }

 private Cursor children(Uri parent){
  Uri uri=DocumentsContract.buildChildDocumentsUriUsingTree(parent,DocumentsContract.getDocumentId(parent));
  String[] columns={Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE,
   Document.COLUMN_SIZE,Document.COLUMN_LAST_MODIFIED};
  return context.getContentResolver().query(uri,columns,null,null,null);
 }

 private void scan(Uri folder,String prefix,int depth)throws Exception{
  if(depth>=32){skip(prefix.substring(0,prefix.length()-1));return;}
  if(mode!=Mode.SEND_ONLY)FolderSync.maintainRecovery(context,folder);
  try(Cursor rows=children(folder)){
   if(!FolderSync.completeListing(rows)){skip(folderPath(prefix));return;}
   while(rows.moveToNext()){
    BackupCancellation.check();
    if(++visited>MAX_ITEMS)throw new IOException("Phone folder has more than 100,000 items.");
    String name=rows.getString(1);
    if(name==null){skip(folderPath(prefix));continue;}
    if(FolderSync.reserved(name))continue;
    String path=prefix+name;
    try{validate(path);}catch(IllegalArgumentException error){skip(path);continue;}
    registerName(path);
    String id=rows.getString(0),mime=rows.getString(2);
    if(id==null||mime==null){skip(path);continue;}
    Uri item=DocumentsContract.buildDocumentUriUsingTree(folder,id);
    if(Document.MIME_TYPE_DIR.equals(mime)){dirs.put(path,item);scan(item,path+"/",depth+1);}
    else{
     if(rows.getLong(3)>BackupRules.MAX_FILE_BYTES){skip(path);continue;}
     try{
      if(System.currentTimeMillis()-lastReport>250){
       lastReport=System.currentTimeMillis();
       progress.accept("Checking phone files… "+phoneFiles.size()+"\n"+path);
      }
      String signature=rows.getLong(3)+":"+rows.getLong(4);
      Store.LanFileState cached=priorState.get(path);
      String digest=cached!=null&&!cached.hash.isEmpty()&&rows.getLong(4)>0&&signature.equals(cached.sig)?cached.hash:hash(item,null);
      if(phoneFiles.containsKey(path))throw new IllegalStateException("Duplicate file name in phone folder.");
      newSig.put(path,signature);
      newHash.put(path,digest);
      phoneFiles.put(path,new LocalFile(item,digest,rows.getLong(4)));
     }catch(InterruptedIOException cancelled){throw cancelled;}
      catch(IOException|SecurityException unreadable){skip(path);}
    }
   }
  }catch(android.database.SQLException|android.database.StaleDataException|SecurityException unavailable){skip(folderPath(prefix));}
 }

 private static String folderPath(String prefix){return prefix.isEmpty()?prefix:prefix.substring(0,prefix.length()-1);}

 private Uri child(Uri folder,String name,boolean directory)throws Exception{
  if(mode!=Mode.SEND_ONLY)FolderSync.maintainRecovery(context,folder);
  try(Cursor rows=children(folder)){
   if(!FolderSync.completeListing(rows))throw new IOException("Could not read the complete phone folder.");
   Uri result=null;
   while(rows.moveToNext()){
    if(!name.equalsIgnoreCase(rows.getString(1)))continue;
    if(result!=null||!name.equals(rows.getString(1))||directory!=Document.MIME_TYPE_DIR.equals(rows.getString(2)))
     throw new LanPeer.Changed();
    result=DocumentsContract.buildDocumentUriUsingTree(folder,rows.getString(0));
   }
   return result;
  }
 }

 private Uri create(Uri folder,String mime,String name)throws IOException{
  Uri result=DocumentsContract.createDocument(context.getContentResolver(),folder,mime,name);
  if(result==null)throw new IOException("Could not create "+name+" on the phone.");
  return result;
 }

 private boolean delete(Uri item)throws IOException{
  return DocumentsContract.deleteDocument(context.getContentResolver(),item);
 }

 /** Deleted on the phone: keep a copy in Version history, then the PC moves its file to a recovery folder. */
 private void deletePc(String path,String remote,long size)throws Exception{
  BackupCancellation.check();
  versions.save(path,"PC",remote,copy->peer.download(path,copy,remote,size));
  peer.delete(path,remote);
 }

 /** Deleted on the PC: keep a copy in Version history, then remove the phone file. */
 private void deletePhone(String path,LocalFile phone)throws Exception{
  BackupCancellation.check();
  versions.save(path,"Phone",phone.hash,copy->{
   try(OutputStream out=new FileOutputStream(copy)){if(!phone.hash.equals(hash(phone.document,out)))throw new LanPeer.Changed();}
  });
  BackupCancellation.check();
  if(!phone.hash.equals(hash(phone.document,null)))throw new LanPeer.Changed();
  if(!delete(phone.document))throw new IOException("Could not remove the phone file.");
  // Remove folders that are now empty, so a folder deleted on the PC disappears from the phone too.
  for(String parent=path;parent.contains("/");){
   parent=parent.substring(0,parent.lastIndexOf('/'));
   Uri folder=dirs.get(parent);
   if(folder==null)break;
   if(mode!=Mode.SEND_ONLY)FolderSync.maintainRecovery(context,folder);
  try(Cursor rows=children(folder)){
    if(!FolderSync.completeListing(rows)||rows.moveToFirst())break;
   }
   if(!delete(folder))break;
   dirs.remove(parent);
  }
 }

 private void registerName(String path)throws IOException{
  String prefix="";
  for(String part:path.split("/")){
   prefix=prefix.isEmpty()?part:prefix+"/"+part;
   String previous=names.putIfAbsent(prefix.toLowerCase(Locale.ROOT),prefix);
   if(previous!=null&&!previous.equals(prefix))throw new IOException("Names differ only by case. Rename one copy and retry.");
  }
 }

 private static void validate(String path){
  String[] parts=path.split("/",-1);
  if(parts.length>32)throw new IllegalArgumentException("Deep file path");
  for(String part:parts){
   if(part.isEmpty()||part.endsWith(".")||part.endsWith(" ")||part.matches("(?i)(CON|PRN|AUX|NUL|COM[1-9¹²³]|LPT[1-9¹²³])(\\..*)?")
    ||part.matches("(?s).*[\\x00-\\x1f\\\\:*?\"<>|].*")||part.getBytes(StandardCharsets.UTF_8).length>240
    ||FolderSync.reserved(part))throw new IllegalArgumentException("Unsupported file name");
  }
 }

 private String hash(Uri document,OutputStream copy)throws Exception{
  try(InputStream input=context.getContentResolver().openInputStream(document)){
   if(input==null)throw new IOException("Could not open a phone file.");
   return BackupRules.hash(input,copy);
  }
 }

 private void upload(String path,LocalFile phone,String remote,long remoteSize)throws Exception{
  File source=File.createTempFile("lan-send-",".tmp",context.getCacheDir());
  try{
   try(OutputStream output=new FileOutputStream(source)){
    if(!phone.hash.equals(hash(phone.document,output)))throw new LanPeer.Changed();
   }
   if(!remote.isEmpty())versions.save(path,"PC",remote,copy->peer.download(path,copy,remote,remoteSize));
   peer.upload(path,source,phone.hash,remote.isEmpty()?"missing":remote);
  }finally{source.delete();}
 }

 private void download(Uri folder,String path,String local,String remote,long size)throws Exception{
  BackupRules.requireFileSize(size);
  File source=File.createTempFile("lan-receive-",".tmp",context.getCacheDir());
  try{
   peer.download(path,source,remote,size);
   String[] parts=path.split("/");
   String dirPath="";
   for(int i=0;i<parts.length-1;i++){
    String name=parts[i];
    dirPath=dirPath.isEmpty()?name:dirPath+"/"+name;
    Uri child=child(folder,name,true);
    if(child==null){
     Uri created=create(folder,Document.MIME_TYPE_DIR,name);
     child=child(folder,name,true);
     if(!created.equals(child))throw new LanPeer.Changed();
    }
    dirs.put(dirPath,child);
    folder=child;
   }
   publish(folder,path,parts[parts.length-1],source,local,remote);
  }finally{source.delete();}
 }

 private void publish(Uri folder,String path,String name,File source,String local,String remote)throws Exception{
  Uri temporary=create(folder,"application/octet-stream","sahl-sync-staging-"+UUID.randomUUID());
  Uri prior=null;
  boolean published=false;
  try{
   try(InputStream input=new FileInputStream(source);OutputStream output=context.getContentResolver().openOutputStream(temporary,"w")){
    if(output==null||!remote.equals(BackupRules.hash(input,output)))throw new LanPeer.Changed();
   }
   if(!remote.equals(hash(temporary,null)))throw new LanPeer.Changed();
   Uri current=child(folder,name,false);
   if(current!=null&&(local.isEmpty()||!local.equals(hash(current,null))))throw new LanPeer.Changed();
   if(current==null&&!local.isEmpty())throw new LanPeer.Changed();
   BackupCancellation.check();
   if(current!=null){
    versions.save(path,"Phone",local,copy->{
     try(OutputStream out=new FileOutputStream(copy)){
      if(!local.equals(hash(current,out)))throw new LanPeer.Changed();
     }
    });
    BackupCancellation.check();
    if(!local.equals(hash(current,null)))throw new LanPeer.Changed();
    prior=DocumentsContract.renameDocument(context.getContentResolver(),current,"sahl-sync-previous-"+UUID.randomUUID()+"-"+name);
    if(prior==null)throw new IOException("Could not save the previous phone copy.");
   }
   Uri renamed=DocumentsContract.renameDocument(context.getContentResolver(),temporary,name);
   if(renamed==null)throw new IOException("Could not publish the downloaded file.");
   temporary=renamed;
   if(!renamed.equals(child(folder,name,false)))throw new LanPeer.Changed();
   published=true;
   if(prior!=null)delete(prior);
  }finally{
   if(!published){
    try{delete(temporary);}
    finally{
     if(prior!=null&&child(folder,name,false)==null)DocumentsContract.renameDocument(context.getContentResolver(),prior,name);
    }
   }
  }
 }
}
