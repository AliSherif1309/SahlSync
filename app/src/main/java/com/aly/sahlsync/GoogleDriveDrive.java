package com.aly.sahlsync;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import org.json.*;

/** CloudDrive implementation for Google Drive REST API v3. */
final class GoogleDriveDrive implements CloudDrive {
 private static final String API="https://www.googleapis.com/drive/v3";
 private static final String UPLOAD_API="https://www.googleapis.com/upload/drive/v3";
 private static final String FOLDER_MIME="application/vnd.google-apps.folder";
 private static final String FIELDS="id,name,mimeType,size,modifiedTime,md5Checksum,version,parents";
 private static final int CHUNK=5*1024*1024; // 5 MiB (multiple of 256 KiB required by Google Drive)

 interface TokenSource { String acquire(boolean forceRefresh)throws Exception; }

 private final TokenSource tokens;
 private final Context context;
 private final String pairId;
 private final UploadSession.ProgressListener progress;
 private String cachedToken;

 GoogleDriveDrive(Context context,String accountId,String pairId,UploadSession.ProgressListener progress){
  this(context,forceRefresh->GoogleAuth.token(context,accountId,forceRefresh),pairId,progress);
 }

 GoogleDriveDrive(Context context,TokenSource tokens,String pairId,UploadSession.ProgressListener progress){
  this.context=context;
  this.tokens=tokens;
  this.pairId=pairId;
  this.progress=progress;
 }

 @Override public String providerName(){return "Google Drive";}
 @Override public boolean wantsQuickXor(){return false;}
 @Override public boolean wantsMd5(){return true;}

 @Override public boolean matchesFingerprint(RemoteItem item,LocalDigest local){
  if(item==null||local==null||local.md5==null||item.fingerprint.isEmpty())return false;
  return item.size==local.size&&item.fingerprint.equalsIgnoreCase(local.md5);
 }

 static String escapeQuery(String value){
  return value.replace("\\","\\\\").replace("'","\\'");
 }

 static long parseRangeNextOffset(String rangeHeader){
  if(rangeHeader==null||!rangeHeader.matches("bytes=0-[0-9]+"))return 0;
  try{return Math.addExact(Long.parseLong(rangeHeader.substring(8)),1);}
  catch(NumberFormatException|ArithmeticException e){return 0;}
 }

 static void requireVersion(String expected,String current,boolean trashed)throws HttpError{
  if(trashed||expected==null||expected.isEmpty()||!expected.equals(current))
   throw new HttpError("Google Drive file changed during sync",412);
 }

 private static final class VersionCheck {
  final String itemId,version;
  VersionCheck(String itemId,String version){this.itemId=itemId;this.version=version;}
 }

 private static final long RESUMABLE_THRESHOLD=5L*1024*1024; // 5 MiB

 static boolean isRateLimit403(String errorBody){
  if(errorBody==null||errorBody.isEmpty())return false;
  return errorBody.contains("userRateLimitExceeded")
   ||errorBody.contains("rateLimitExceeded")
   ||errorBody.contains("sharingRateLimitExceeded")
   ||errorBody.contains("backendError");
 }

 private static HttpError httpError(HttpURLConnection c,int status){
  String retryAfter=c.getHeaderField("Retry-After");
  if(status==403&&isRateLimit403(readErrorBody(c)))return new HttpError("Google Drive",429,retryAfter);
  return new HttpError("Google Drive",status,retryAfter);
 }

 private static String readErrorBody(HttpURLConnection c){
  InputStream err=c.getErrorStream();
  if(err==null)return "";
  try(InputStream in=err;ByteArrayOutputStream out=new ByteArrayOutputStream()){
   byte[] buf=new byte[1024];int n;
   while(out.size()<4096&&(n=in.read(buf,0,Math.min(buf.length,4096-out.size())))!=-1)out.write(buf,0,n);
   return out.toString(StandardCharsets.UTF_8.name());
  }catch(IOException ignored){return "";}
 }

 private String checkVersion(String token,VersionCheck expected)throws Exception{
  BackupCancellation.check();
  String url=API+"/files/"+Uri.encode(expected.itemId)+"?fields=version,trashed&supportsAllDrives=true";
  HttpURLConnection c=(HttpURLConnection)URI.create(url).toURL().openConnection();
  try{
   c.setInstanceFollowRedirects(false);c.setConnectTimeout(30000);c.setReadTimeout(60000);
   c.setRequestProperty("Authorization","Bearer "+token);
   int status=c.getResponseCode();
   if(status==404||status==410)throw new HttpError("Google Drive file changed during sync",412);
   if(status!=200)throw httpError(c,status);
   JSONObject metadata=readJson(c);
   requireVersion(expected.version,metadata.optString("version"),metadata.optBoolean("trashed"));
   return c.getHeaderField("ETag");
  }finally{c.disconnect();}
 }

 private interface Request<T> { T send(String token)throws Exception; }

 private <T> T authorized(Request<T> req)throws Exception{
  BackupCancellation.check();
  if(cachedToken==null)cachedToken=tokens.acquire(false);
  try{return req.send(cachedToken);}
  catch(HttpError e){if(e.status!=401)throw e;}
  BackupCancellation.check();
  cachedToken=tokens.acquire(true);
  BackupCancellation.check();
  try{return req.send(cachedToken);}
  catch(HttpError e){
   if(e.status==401)throw new AuthRequired("Sign in to Google Drive to continue",e);
   throw e;
  }
 }

 RemoteItem rootFolder()throws Exception{
  return BackupRetry.executeWithRetry(3,()->authorized(token->toRemoteItem(sendJson("GET",API+"/files/root?fields="+Uri.encode(FIELDS)+"&supportsAllDrives=true",null,token))));
 }

 @Override public RemoteItem item(String parentId,String name)throws Exception{
  BackupRules.validateName(name);
  String q="'"+escapeQuery(parentId)+"' in parents and name = '"+escapeQuery(name)+"' and trashed = false";
  String url=API+"/files?q="+Uri.encode(q)+"&fields="+Uri.encode("files("+FIELDS+")")+"&pageSize=2&supportsAllDrives=true&includeItemsFromAllDrives=true";
  JSONObject res=BackupRetry.executeWithRetry(3,()->authorized(token->sendJson("GET",url,null,token)));
  JSONArray files=res.optJSONArray("files");
  if(files==null||files.length()==0)return null;
  if(files.length()>1)throw new IOException("Multiple Google Drive items share the name "+name);
  return toRemoteItem(files.getJSONObject(0));
 }

 @Override public List<RemoteItem> children(String parentId)throws Exception{
  List<RemoteItem> result=new ArrayList<>();
  String q="'"+escapeQuery(parentId)+"' in parents and trashed = false";
  String pageToken=null;
  int pages=0;
  do{
   if(++pages>500)throw new IOException("Too many items in folder");
   StringBuilder url=new StringBuilder(API).append("/files?q=").append(Uri.encode(q))
    .append("&fields=").append(Uri.encode("nextPageToken,incompleteSearch,files("+FIELDS+")"))
    .append("&pageSize=1000&supportsAllDrives=true&includeItemsFromAllDrives=true");
   if(pageToken!=null)url.append("&pageToken=").append(Uri.encode(pageToken));
   String finalUrl=url.toString();
   JSONObject page=BackupRetry.executeWithRetry(3,()->authorized(token->sendJson("GET",finalUrl,null,token)));
   if(page.optBoolean("incompleteSearch"))throw new IOException("Google Drive returned an incomplete folder listing");
   JSONArray files=page.optJSONArray("files");
   if(files!=null)for(int i=0;i<files.length();i++)result.add(toRemoteItem(files.getJSONObject(i)));
   pageToken=page.optString("nextPageToken","");
   if(pageToken.isEmpty())pageToken=null;
  }while(pageToken!=null);
  return result;
 }

 @Override public String ensureFolder(String parentId,String name)throws Exception{
  BackupRules.validateName(name);
  RemoteItem existing=item(parentId,name);
  if(existing!=null){
   if(!existing.folder)throw new IOException("A file blocks the destination folder");
   return existing.id;
  }
  JSONObject body=new JSONObject()
   .put("name",name)
   .put("mimeType",FOLDER_MIME)
   .put("parents",new JSONArray().put(parentId));
  JSONObject created=authorized(token->sendJson("POST",API+"/files?fields="+Uri.encode(FIELDS)+"&supportsAllDrives=true",body,token));
  return created.getString("id");
 }

 @Override public String contentHash(String itemId)throws Exception{
  return BackupRetry.executeWithRetry(3,()->authorized(token->streamContent(itemId,token,null)));
 }

 @Override public String download(String itemId,File destination)throws Exception{
  return BackupRetry.executeWithRetry(3,()->{
   try(OutputStream out=new FileOutputStream(destination)){
    return authorized(token->streamContent(itemId,token,out));
   }
  });
 }

 private String streamContent(String itemId,String token,OutputStream out)throws Exception{
  BackupCancellation.check();
  String url=API+"/files/"+Uri.encode(itemId)+"?alt=media&supportsAllDrives=true";
  HttpURLConnection c=(HttpURLConnection)URI.create(url).toURL().openConnection();
  try{
   c.setInstanceFollowRedirects(false);c.setConnectTimeout(30000);c.setReadTimeout(60000);
   c.setRequestMethod("GET");c.setRequestProperty("Authorization","Bearer "+token);
   int status=c.getResponseCode();
   if(status<200||status>=300)throw httpError(c,status);
   BackupRules.requireFileSize(c.getContentLengthLong());
   try(InputStream in=c.getInputStream()){return BackupRules.hash(in,out);}
  }finally{c.disconnect();}
 }

 @Override public RemoteItem upload(String parentId,String name,File source,String sha256)throws Exception{
  BackupRules.requireFileSize(source.length());
  if(source.length()<=RESUMABLE_THRESHOLD){
   JSONObject meta=new JSONObject().put("name",name).put("parents",new JSONArray().put(parentId));
   for(int attempt=0;;attempt++){
    try{
     return authorized(token->uploadMultipart(meta,source,token));
    }catch(HttpError e){
     if(e.status!=429||attempt>=3)throw e;
     BackupRetry.sleepCancellable(BackupRetry.retryDelayMillis(e,attempt));
    }
   }
  }
  if(sha256!=null){
   RemoteItem resumed=resumeUpload(parentId,name,source,sha256);
   if(resumed!=null)return resumed;
  }
  JSONObject meta=new JSONObject().put("name",name).put("parents",new JSONArray().put(parentId));
  String initUrl=UPLOAD_API+"/files?uploadType=resumable&fields="+Uri.encode(FIELDS)+"&supportsAllDrives=true";
  String sessionUri=authorized(token->startResumable("POST",initUrl,meta,source.length(),token,null));
  String key=sha256!=null?checkpointKey(parentId,name):null;
  if(key!=null){
   JSONObject cp=new JSONObject().put("identity",identity(parentId,name,sha256)).put("url",sessionUri);
   checkpoints().edit().putString(key,cp.toString()).commit();
  }
  return sendResumable(sessionUri,source,0,false,key,null);
 }

 private RemoteItem uploadMultipart(JSONObject meta,File source,String token)throws Exception{
  BackupCancellation.check();
  String boundary="sahl-"+UUID.randomUUID().toString();
  byte[] head=("--"+boundary+"\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n"
   +meta.toString()+"\r\n--"+boundary+"\r\nContent-Type: application/octet-stream\r\n\r\n")
   .getBytes(StandardCharsets.UTF_8);
  byte[] tail=("\r\n--"+boundary+"--\r\n").getBytes(StandardCharsets.UTF_8);
  long totalLength=head.length+source.length()+tail.length;
  String url=UPLOAD_API+"/files?uploadType=multipart&fields="+Uri.encode(FIELDS)+"&supportsAllDrives=true";
  HttpURLConnection c=(HttpURLConnection)URI.create(url).toURL().openConnection();
  try{
   c.setInstanceFollowRedirects(false);c.setConnectTimeout(30000);c.setReadTimeout(120000);
   c.setRequestMethod("POST");
   c.setRequestProperty("Authorization","Bearer "+token);
   c.setRequestProperty("Content-Type","multipart/related; boundary="+boundary);
   c.setDoOutput(true);
   c.setFixedLengthStreamingMode(totalLength);
   try(OutputStream out=c.getOutputStream();InputStream in=new FileInputStream(source)){
    out.write(head);
    byte[] buf=new byte[65536];int n;
    while((n=in.read(buf))!=-1){BackupCancellation.check();out.write(buf,0,n);}
    out.write(tail);
   }
   int status=c.getResponseCode();
   if(status<200||status>=300)throw httpError(c,status);
   return toRemoteItem(readJson(c));
  }finally{c.disconnect();}
 }

 @Override public RemoteItem update(RemoteItem expected,File source)throws Exception{
  BackupRules.requireFileSize(source.length());
  VersionCheck version=new VersionCheck(expected.id,expected.versionTag);
  String key=pairId!=null&&source.length()>RESUMABLE_THRESHOLD?pairId+":update:"+expected.id:null;
  String updateIdentity=expected.id+"\n"+expected.versionTag+"\n"+source.length();
  if(key!=null){
   JSONObject cp=new JSONObject(checkpoints().getString(key,"{}"));
   String savedUrl=cp.optString("url");
   if(updateIdentity.equals(cp.optString("identity"))&&!savedUrl.isEmpty()){
    SessionStatus st=uploadStatus(savedUrl,source.length());
    if(st.completed!=null)return completed(st.completed,source.length(),true,key);
    if(st.offset>=0){
     Store.history(context,pairId,"Google Drive update checkpoint: "+st.offset+" of "+source.length()+" bytes already accepted.");
     return sendResumable(savedUrl,source,st.offset,st.offset>0,key,version);
    }
    checkpoints().edit().remove(key).apply();
   }
  }
  String initUrl=UPLOAD_API+"/files/"+Uri.encode(expected.id)+"?uploadType=resumable&fields="+Uri.encode(FIELDS)+"&supportsAllDrives=true";
  String sessionUri=authorized(token->startResumable("PATCH",initUrl,new JSONObject(),source.length(),token,checkVersion(token,version)));
  if(key!=null){
   JSONObject cp=new JSONObject().put("identity",updateIdentity).put("url",sessionUri);
   checkpoints().edit().putString(key,cp.toString()).commit();
  }
  return sendResumable(sessionUri,source,0,false,key,version);
 }

 @Override public boolean hasUploadCheckpoint(String parentId,String name,String sha256){
  if(pairId==null||sha256==null)return false;
  try{
   JSONObject cp=new JSONObject(checkpoints().getString(checkpointKey(parentId,name),"{}"));
   return identity(parentId,name,sha256).equals(cp.optString("identity"))&&!cp.optString("url").isEmpty();
  }catch(Exception ignored){return false;}
 }

 @Override public RemoteItem resumeUpload(String parentId,String name,File source,String sha256)throws Exception{
  if(pairId==null||sha256==null||source.length()<=RESUMABLE_THRESHOLD)return null;
  String key=checkpointKey(parentId,name);
  JSONObject cp=new JSONObject(checkpoints().getString(key,"{}"));
  if(!identity(parentId,name,sha256).equals(cp.optString("identity")))return null;
  String sessionUri=cp.optString("url");
  if(sessionUri.isEmpty())return null;
  SessionStatus status=uploadStatus(sessionUri,source.length());
  if(status.completed!=null)return completed(status.completed,source.length(),true,key);
  if(status.offset<0){
   checkpoints().edit().remove(key).apply();
   return null;
  }
  if(pairId!=null)Store.history(context,pairId,"Google Drive upload checkpoint: "+status.offset+" of "+source.length()+" bytes already accepted.");
  return sendResumable(sessionUri,source,status.offset,status.offset>0,key,null);
 }

 @Override public void delete(String itemId,String versionTag)throws Exception{
  JSONObject body=new JSONObject().put("trashed",true);
  VersionCheck version=new VersionCheck(itemId,versionTag);
  authorized(token->sendJson("PATCH",API+"/files/"+Uri.encode(itemId)+"?supportsAllDrives=true",body,token,checkVersion(token,version)));
 }

 static final class SessionStatus {
  final long offset;
  final JSONObject completed;
  SessionStatus(long offset,JSONObject completed){this.offset=offset;this.completed=completed;}
 }

 static long confirmedOffset(String range,long length)throws IOException{
  long next=parseRangeNextOffset(range);
  if((range!=null&&!range.isEmpty()&&next==0)||next>=length)
   throw new IOException("Invalid Google Drive resumable upload offset");
  return next;
 }

 interface StatusProbe { SessionStatus query()throws Exception; }

 static SessionStatus recoverChunkStatus(String range,long length,StatusProbe probe)throws Exception{
  if(range==null||range.isEmpty())return probe.query();
  return new SessionStatus(confirmedOffset(range,length),null);
 }

 private SessionStatus uploadStatus(String sessionUri,long length)throws Exception{
  try{
   HttpURLConnection c=openSessionConnection(sessionUri,"PUT");
   try{
    c.setRequestProperty("Content-Range","bytes */"+length);
    c.setFixedLengthStreamingMode(0);c.setDoOutput(true);
    try(OutputStream out=c.getOutputStream()){out.flush();}
    int status=c.getResponseCode();
    if(status==200||status==201)return new SessionStatus(length,readJson(c));
    if(status==308)return new SessionStatus(confirmedOffset(c.getHeaderField("Range"),length),null);
    if(status==404||status==410)return new SessionStatus(-1,null);
    throw httpError(c,status);
   }finally{c.disconnect();}
  }catch(HttpError e){throw e;}
   catch(IOException e){throw new ConnectionInterrupted("Upload status unavailable",e);}
 }

 private RemoteItem completed(JSONObject response,long length,boolean resumed,String key)throws Exception{
  RemoteItem item=toRemoteItem(response);
  if(key!=null)checkpoints().edit().remove(key).apply();
  if(progress!=null)progress.onProgress(length,length,resumed);
  return item;
 }

 private SharedPreferences checkpoints(){
  return context.getSharedPreferences("gdrive-upload-checkpoints",Context.MODE_PRIVATE);
 }

 private String checkpointKey(String parentId,String name){return (pairId==null?"":pairId)+":"+parentId+"/"+name;}
 private static String identity(String parentId,String name,String sha256){return parentId+"/"+name+"\n"+sha256;}

 private String startResumable(String method,String url,JSONObject body,long totalBytes,String token,String etag)throws Exception{
  BackupCancellation.check();
  HttpURLConnection c=(HttpURLConnection)URI.create(url).toURL().openConnection();
  try{
   c.setInstanceFollowRedirects(false);c.setConnectTimeout(30000);c.setReadTimeout(60000);
   c.setRequestMethod(method);
   c.setRequestProperty("Authorization","Bearer "+token);
   c.setRequestProperty("Content-Type","application/json; charset=UTF-8");
   if(etag!=null)c.setRequestProperty("If-Match",etag);
   c.setRequestProperty("X-Upload-Content-Length",String.valueOf(totalBytes));
   byte[] bytes=body.toString().getBytes(StandardCharsets.UTF_8);
   c.setDoOutput(true);c.setFixedLengthStreamingMode(bytes.length);
   try(OutputStream out=c.getOutputStream()){out.write(bytes);}
   int status=c.getResponseCode();
   if(status<200||status>=300)throw httpError(c,status);
   String location=c.getHeaderField("Location");
   if(location==null||location.isEmpty())throw new IOException("Google Drive did not return an upload session URL");
   return location;
  }finally{c.disconnect();}
 }

 private RemoteItem sendResumable(String sessionUri,File file,long offset,boolean resumed,String key,VersionCheck expected)throws Exception{
  long length=file.length();
  if(progress!=null)progress.onProgress(offset,length,resumed);
  int stalls=0;
  int chunkRetries=0;
  try(RandomAccessFile input=new RandomAccessFile(file,"r")){
   byte[] buffer=new byte[CHUNK];
   do{
    BackupCancellation.check();
    int count=(int)Math.min(buffer.length,length-offset);
    input.seek(offset);
    input.readFully(buffer,0,count);
    String etag=expected!=null&&offset+count==length?authorized(token->checkVersion(token,expected)):null;
    String range;
    try{
     HttpURLConnection c=openSessionConnection(sessionUri,"PUT");
     try{
      c.setRequestProperty("Content-Type","application/octet-stream");
      if(length>0)c.setRequestProperty("Content-Range","bytes "+offset+"-"+(offset+count-1)+"/"+length);
      if(etag!=null)c.setRequestProperty("If-Match",etag);
      c.setDoOutput(true);c.setFixedLengthStreamingMode(count);
      try(OutputStream out=c.getOutputStream()){
       for(int pos=0;pos<count;pos+=65536){
        BackupCancellation.check();
        out.write(buffer,pos,Math.min(65536,count-pos));
       }
      }
      int status=c.getResponseCode();
      if(status==200||status==201)return completed(readJson(c),length,resumed,key);
      if(status!=308||length==0){
       if((status==404||status==410||status==412)&&key!=null)checkpoints().edit().remove(key).apply();
       throw httpError(c,status);
      }
      range=c.getHeaderField("Range");
      chunkRetries=0;
     }catch(HttpError e){throw e;}
      catch(IOException e){throw new ConnectionInterrupted("Upload connection interrupted",e);}
      finally{c.disconnect();}
    }catch(Exception chunkError){
     BackupCancellation.check();
     if(chunkRetries>=3||!BackupRetry.isRetryable(chunkError))throw chunkError;
     long delay=BackupRetry.retryDelayMillis(chunkError,chunkRetries);
     chunkRetries++;
     BackupRetry.sleepCancellable(delay);
     SessionStatus probed=uploadStatus(sessionUri,length);
     if(probed.completed!=null)return completed(probed.completed,length,true,key);
     if(probed.offset<0){
      if(key!=null)checkpoints().edit().remove(key).apply();
      throw new ConnectionInterrupted("Google Drive upload session expired",null);
     }
     offset=probed.offset;
     if(progress!=null)progress.onProgress(offset,length,true);
     continue;
    }
    SessionStatus status=recoverChunkStatus(range,length,()->uploadStatus(sessionUri,length));
    if(status.completed!=null)return completed(status.completed,length,resumed,key);
    if(status.offset<0){
     if(key!=null)checkpoints().edit().remove(key).apply();
     throw new ConnectionInterrupted("Google Drive upload session expired",null);
    }
    long next=status.offset;
    if(next>offset+count)throw new IOException("Google Drive reported bytes outside the sent chunk");
    if(next<=offset){
     if(++stalls>=3)throw new ConnectionInterrupted("Google Drive upload did not advance",null);
    }else stalls=0;
    offset=next;
    if(progress!=null)progress.onProgress(offset,length,resumed);
   }while(offset<length);
  }
  throw new IOException("Google Drive upload did not complete");
 }

 private static HttpURLConnection openSessionConnection(String sessionUri,String method)throws Exception{
  BackupCancellation.check();
  URI uri=URI.create(sessionUri);
  if(!"https".equals(uri.getScheme())||uri.getHost()==null||uri.getUserInfo()!=null)
   throw new IOException("Invalid Google Drive upload session address");
  HttpURLConnection c=(HttpURLConnection)uri.toURL().openConnection();
  c.setInstanceFollowRedirects(false);c.setConnectTimeout(30000);c.setReadTimeout(60000);
  c.setRequestMethod(method);
  return c;
 }

 private static JSONObject sendJson(String method,String url,JSONObject body,String token)throws Exception{
  return sendJson(method,url,body,token,null);
 }

 private static JSONObject sendJson(String method,String url,JSONObject body,String token,String etag)throws Exception{
  BackupCancellation.check();
  URI uri=URI.create(url);
  if(!"https".equals(uri.getScheme())||!"www.googleapis.com".equals(uri.getHost()))
   throw new IOException("Untrusted Google Drive address");
  HttpURLConnection c=(HttpURLConnection)uri.toURL().openConnection();
  try{
   c.setInstanceFollowRedirects(false);c.setConnectTimeout(30000);c.setReadTimeout(60000);
   c.setRequestMethod(method);c.setRequestProperty("Authorization","Bearer "+token);
   if(etag!=null)c.setRequestProperty("If-Match",etag);
   if(body!=null){
    byte[] data=body.toString().getBytes(StandardCharsets.UTF_8);
    c.setDoOutput(true);c.setRequestProperty("Content-Type","application/json; charset=UTF-8");
    c.setFixedLengthStreamingMode(data.length);
    try(OutputStream out=c.getOutputStream()){out.write(data);}
   }
   int status=c.getResponseCode();
   if(status<200||status>=300)throw httpError(c,status);
   return readJson(c);
  }finally{c.disconnect();}
 }

 private static JSONObject readJson(HttpURLConnection c)throws Exception{
  try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
   byte[] buf=new byte[8192];int n;
   while((n=in.read(buf))!=-1){
    if(out.size()+n>4*1024*1024)throw new IOException("Response too large");
    out.write(buf,0,n);
   }
   return new JSONObject(out.size()==0?"{}":out.toString(StandardCharsets.UTF_8.name()));
  }
 }

 static RemoteItem toRemoteItem(JSONObject json)throws Exception{
  String mime=json.optString("mimeType");
  boolean folder=FOLDER_MIME.equals(mime);
  boolean workspaceDoc=!folder&&mime.startsWith("application/vnd.google-apps.");
  boolean supported=folder||!workspaceDoc;
  long size=0;
  if(!folder){
   String rawSize=json.optString("size","");
   size=rawSize.isEmpty()?-1:Long.parseLong(rawSize);
  }
  String version=json.has("version")?String.valueOf(json.get("version")):json.optString("modifiedTime");
  JSONArray parents=json.optJSONArray("parents");
  String parentId=parents!=null&&parents.length()>0?parents.optString(0):"";
  return new RemoteItem(
   json.getString("id"),
   json.getString("name"),
   folder,
   size,
   parseModified(json.optString("modifiedTime")),
   version,
   json.optString("md5Checksum"),
   parentId,
   supported,
   supported?null:"Google Docs/Sheets/Slides cannot be synced as files."
  );
 }

 private static long parseModified(String timestamp){
  if(timestamp==null||timestamp.isEmpty())return 0;
  try{return Instant.parse(timestamp).toEpochMilli();}
  catch(java.time.DateTimeException e){return 0;}
 }
}
