package com.aly.sahlsync;

import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.net.ssl.*;

final class LanPeer {
 private static final String HEX="[0-9a-f]{64}";
 private static final long RESUME_THRESHOLD_BYTES=1024L*1024L;
 private static final long[] RECONNECT_DELAYS_MS={3000L,5000L,8000L,10000L};

 interface Ping { void ping()throws IOException; }

 private static final class Endpoint {
  final String host,address,code;
  final int port;
  Endpoint(String host,int port,String code){
   this.host=host;this.port=port;this.address="https://"+host+":"+port;this.code=code;
  }
 }

 private final String token;
 private final SSLSocketFactory sockets;
 private volatile Endpoint endpoint;
 private Consumer<String> endpointListener,statusListener;
 private File partial,ticketFile;
 final String identity;
 Function<String,String> discoverer=LanPeer::discover;
 BackupRetry.Sleeper sleeper=BackupRetry::sleepCancellable;
 Ping pingCheck=this::verifyPairing;

 private static String[] parseFields(String code){
  String[] fields=code.trim().split("\\s+");
  if(fields.length!=4||!fields[0].equals("SAHL1")||!fields[2].matches(HEX)||!fields[3].matches(HEX))
   throw new IllegalArgumentException("Check the pairing code on your PC.");
  return fields;
 }

 private static Endpoint parseEndpoint(String code){
  String trimmed=code.trim();
  String[] fields=parseFields(trimmed);
  String[] parts=fields[1].split(":",-1);
  if(parts.length!=2||!parts[1].matches("[0-9]{1,5}"))throw new IllegalArgumentException("Invalid PC address.");
  String[] octets=parts[0].split("\\.",-1);
  if(octets.length!=4)throw new IllegalArgumentException("Use the PC's local IPv4 address.");
  for(String part:octets)if(!part.matches("0|[1-9][0-9]{0,2}")||Integer.parseInt(part)>255)
   throw new IllegalArgumentException("Invalid PC address.");
  int a=Integer.parseInt(octets[0]),b=Integer.parseInt(octets[1]),port=Integer.parseInt(parts[1]);
  // Debug builds can exercise the same protocol using an ADB reverse port.
  boolean localTest=BuildConfig.DEBUG&&parts[0].equals("127.0.0.1");
  if(port<1||port>65535||!(localTest||a==10||a==172&&b>=16&&b<=31||a==192&&b==168))
   throw new IllegalArgumentException("Use a private Wi-Fi address and a valid port.");
  return new Endpoint(parts[0],port,trimmed);
 }

 LanPeer(String code)throws GeneralSecurityException {
  String[] fields=parseFields(code);
  endpoint=parseEndpoint(code);
  token=fields[3];
  identity=fields[2];
  SSLContext tls=SSLContext.getInstance("TLS");
  tls.init(null,new TrustManager[]{new X509TrustManager(){
   @Override public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}
   @Override public void checkClientTrusted(X509Certificate[] chain,String type)throws CertificateException{
    throw new CertificateException("Client certificates are not used.");
   }
   @Override public void checkServerTrusted(X509Certificate[] chain,String type)throws CertificateException{
    if(chain==null||chain.length==0)throw new CertificateException("Missing PC certificate.");
    chain[0].checkValidity();
    try{
     byte[] hash=MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded());
     byte[] expected=new byte[32];
     for(int i=0;i<expected.length;i++)expected[i]=(byte)Integer.parseInt(identity.substring(i*2,i*2+2),16);
     if(!MessageDigest.isEqual(hash,expected))throw new CertificateException("PC certificate changed.");
    }catch(NoSuchAlgorithmException error){throw new CertificateException(error);}
   }
  }},null);
  sockets=tls.getSocketFactory();
 }

 String currentCode(){return endpoint.code;}

 boolean updateEndpoint(String code){
  String[] fields=parseFields(code);
  if(!identity.equals(fields[2])||!token.equals(fields[3]))
   throw new IllegalArgumentException("Discovered PC does not match the paired identity.");
  Endpoint next=parseEndpoint(code);
  Endpoint current=this.endpoint;
  if(current.code.equals(next.code))return false;
  this.endpoint=next;
  return true;
 }

 LanPeer onEndpointChanged(Consumer<String> listener){this.endpointListener=listener;return this;}
 LanPeer onStatus(Consumer<String> listener){this.statusListener=listener;return this;}

 <T> T executeWithReconnect(BackupRetry.RetryableCall<T> call)throws Exception{
  Exception lastError;
  try{
   return BackupRetry.executeWithRetry(3,call,sleeper);
  }catch(Exception error){
   BackupCancellation.check();
   if(!BackupRetry.connectionFailure(error)||error instanceof SSLHandshakeException||error instanceof Changed)
    throw error;
   lastError=error;
  }
  for(int round=0;round<RECONNECT_DELAYS_MS.length;round++){
   BackupCancellation.check();
   if(statusListener!=null)statusListener.accept("Looking for your PC on Wi-Fi…");
   String found=discoverer.apply(endpoint.code);
   BackupCancellation.check();
   boolean readyToRetry=false;
   if(found!=null){
    if(updateEndpoint(found)&&endpointListener!=null)endpointListener.accept(found);
    readyToRetry=true;
   }else{
    try{
     pingCheck.ping();
     readyToRetry=true;
    }catch(SSLHandshakeException fatal){
     throw fatal;
    }catch(InterruptedIOException interrupted){
     BackupCancellation.check();
    }catch(Exception ignored){/* Wait and try again. */}
   }
   if(readyToRetry){
    try{
     return call.run();
    }catch(Exception retryError){
     BackupCancellation.check();
     if(!BackupRetry.isRetryable(retryError))throw retryError;
     lastError=retryError;
    }
   }
   if(round+1<RECONNECT_DELAYS_MS.length)sleeper.sleep(RECONNECT_DELAYS_MS[round]);
  }
  throw lastError;
 }

 private HttpsURLConnection connect(String route,String method)throws IOException{
  return connect(route,method,60000);
 }

 private HttpsURLConnection connect(String route,String method,int readTimeoutMs)throws IOException{
  Endpoint ep=this.endpoint;
  HttpsURLConnection connection=(HttpsURLConnection)new URL(ep.address+route).openConnection(Proxy.NO_PROXY);
  connection.setSSLSocketFactory(sockets);
  // The certificate is authenticated by its pairing fingerprint.
  connection.setHostnameVerifier((name,session)->ep.host.equals(name));
  connection.setInstanceFollowRedirects(false);
  connection.setConnectTimeout(15000);
  connection.setReadTimeout(readTimeoutMs);
  connection.setRequestMethod(method);
  connection.setRequestProperty("Authorization","Bearer "+token);
  return connection;
 }

 private static void drain(HttpURLConnection connection){
  try(InputStream in=connection.getInputStream()){
   byte[] buffer=new byte[1024];
   int totalRead=0,n;
   while(totalRead<4096&&(n=in.read(buffer,0,Math.min(buffer.length,4096-totalRead)))!=-1)totalRead+=n;
  }catch(IOException ignored){}
 }

 void verifyPairing()throws IOException{
  HttpsURLConnection connection=connect("/v1/ping","GET");
  try{check(connection);drain(connection);}finally{connection.disconnect();}
 }

 JSONObject inventory()throws Exception{
  return executeWithReconnect(()->{
   HttpsURLConnection connection=connect("/v1/manifest","GET",180_000);
   try{
    check(connection);
    try(InputStream input=connection.getInputStream();ByteArrayOutputStream output=new ByteArrayOutputStream()){
     byte[] bytes=new byte[262144];
     int count;
     while((count=input.read(bytes))!=-1){
      BackupCancellation.check();
      if(output.size()+count>16*1024*1024)throw new IOException("PC inventory is too large.");
      output.write(bytes,0,count);
     }
     return new JSONObject(output.toString("UTF-8"));
    }
   }finally{connection.disconnect();}
  });
 }

 void enableResume(File cache,String key){
  String prefix="lan-resume-"+java.util.UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
  partial=new File(cache,prefix+".part");
  ticketFile=new File(cache,prefix+".txt");
 }

 void upload(String name,File source,String hash,String expected)throws Exception{
  long length=source.length();
  boolean useResume=partial!=null&&length>=RESUME_THRESHOLD_BYTES;
  executeWithReconnect(()->{
   long offset=useResume?uploadOffset(name,hash,expected,length):0;
   HttpsURLConnection connection=connect("/v1/file"+pathQuery(name),"PUT",120_000);
   try{
    uploadHeaders(connection,hash,expected,length,useResume);
    if(useResume)connection.setRequestProperty("X-Sahl-Offset",Long.toString(offset));
    connection.setDoOutput(true);
    connection.setFixedLengthStreamingMode(length-offset);
    try(RandomAccessFile input=new RandomAccessFile(source,"r");OutputStream output=connection.getOutputStream()){
     input.seek(offset);
     byte[] bytes=new byte[262144];
     int count;
     long sent=offset;track(name,sent,length);
     while((count=input.read(bytes))!=-1){BackupCancellation.check();output.write(bytes,0,count);sent+=count;moved=sent;}
    }
    check(connection);
    drain(connection);
    return null;
   }finally{connection.disconnect();}
  });
 }

 private long uploadOffset(String name,String hash,String expected,long length)throws Exception{
  HttpsURLConnection connection=connect("/v1/upload-offset"+pathQuery(name),"GET");
  try{
   uploadHeaders(connection,hash,expected,length,true);
   check(connection);
   try(InputStream input=connection.getInputStream()){
    byte[] body=new byte[128];
    int size=0,count;
    while(size<body.length&&(count=input.read(body,size,body.length-size))!=-1)size+=count;
    if(size==body.length)throw new IOException("Invalid upload checkpoint.");
    long offset=new JSONObject(new String(body,0,size,StandardCharsets.UTF_8)).getLong("offset");
    if(offset<0||offset>length)throw new IOException("Invalid upload checkpoint.");
    return offset;
   }
  }finally{connection.disconnect();}
 }

 private void uploadHeaders(HttpsURLConnection connection,String hash,String expected,long length,boolean useResume){
  connection.setRequestProperty("If-Match",expected);
  connection.setRequestProperty("X-Sahl-SHA256",hash);
  if(useResume)connection.setRequestProperty("X-Sahl-Total",Long.toString(length));
 }

 void download(String name,File destination,String expected,long size)throws Exception{
  BackupRules.requireFileSize(size);
  executeWithReconnect(()->{
   if(partial==null||size<RESUME_THRESHOLD_BYTES){
    HttpsURLConnection connection=connect("/v1/file"+pathQuery(name),"GET",120_000);
    try{
     connection.setRequestProperty("If-Match",expected);
     check(connection);
     try(InputStream input=connection.getInputStream();OutputStream output=new FileOutputStream(destination)){
      String hash=BackupRules.hash(input,output);
      if(destination.length()<size)throw new EOFException("Download interrupted. Retry to continue.");
      if(!expected.equals(hash)||destination.length()!=size)throw new Changed();
     }
    }finally{connection.disconnect();}
    return null;
   }
   String ticket=name+"\n"+expected+"\n"+size;
   boolean matches=ticketFile.isFile()&&new String(java.nio.file.Files.readAllBytes(ticketFile.toPath()),StandardCharsets.UTF_8).equals(ticket);
   if(!matches||partial.length()>size){
    java.nio.file.Files.deleteIfExists(partial.toPath());
    java.nio.file.Files.write(ticketFile.toPath(),ticket.getBytes(StandardCharsets.UTF_8));
   }
   long offset=partial.length();
   try{
    if(offset<size||!partial.isFile())receive(name,expected,size,offset);
    try(InputStream input=new FileInputStream(partial);OutputStream output=new FileOutputStream(destination)){
     if(!expected.equals(BackupRules.hash(input,output))||destination.length()!=size)throw new Changed();
    }
   }catch(Changed error){
    clearDownload();
    throw error;
   }
   clearDownload();
   return null;
  });
 }

 private void clearDownload()throws IOException{
  java.nio.file.Files.deleteIfExists(partial.toPath());
  java.nio.file.Files.deleteIfExists(ticketFile.toPath());
 }

 private void receive(String name,String expected,long size,long offset)throws Exception{
  HttpsURLConnection connection=connect("/v1/file"+pathQuery(name),"GET",120_000);
  try{
   connection.setRequestProperty("If-Match",expected);
   if(offset>0)connection.setRequestProperty("Range","bytes="+offset+"-");
   int status=connection.getResponseCode();
   boolean append=offset>0&&status==206;
   if(append){
    String range="bytes "+offset+"-"+(size-1)+"/"+size;
    if(!range.equals(connection.getHeaderField("Content-Range")))throw new Changed();
   }else check(connection);
   long remaining=size-(append?offset:0);
   track(name,size-remaining,size);
   try(InputStream in=connection.getInputStream();OutputStream out=new FileOutputStream(partial,append)){
    byte[] block=new byte[262144];
    int count;
    while((count=in.read(block))!=-1){
     BackupCancellation.check();
     if(count>remaining)throw new Changed();
     out.write(block,0,count);
     remaining-=count;moved=size-remaining;
    }
   }
   if(remaining!=0)throw new EOFException("Download interrupted. Retry to continue.");
  }finally{connection.disconnect();}
 }

 private static String pathQuery(String name)throws UnsupportedEncodingException{
  return "?path="+URLEncoder.encode(name,StandardCharsets.UTF_8.name());
 }

 /** Deletes a PC file only if it still has the expected contents. The PC keeps it in a recovery folder. */
 void delete(String name,String expected)throws Exception{
  executeWithReconnect(()->{
   HttpsURLConnection connection=connect("/v1/file"+pathQuery(name),"DELETE");
   try{connection.setRequestProperty("If-Match",expected);check(connection);drain(connection);return null;}
   finally{connection.disconnect();}
  });
 }

 /**
  * Finds the paired PC on the current Wi-Fi when its address changed. The reply is only trusted for the
  * address: every connection is still checked against the pinned certificate fingerprint.
  */
 static String discover(String code){
  String[] fields=code.trim().split("\\s+");
  if(fields.length!=4)return null;
  int port;
  try{port=Integer.parseInt(fields[1].substring(fields[1].indexOf(':')+1));}
  catch(Exception invalid){return null;}
  Set<InetAddress> targets=new LinkedHashSet<>();
  try{targets.add(InetAddress.getByName("255.255.255.255"));}catch(UnknownHostException ignored){}
  try{
   Enumeration<NetworkInterface> ifaces=NetworkInterface.getNetworkInterfaces();
   while(ifaces!=null&&ifaces.hasMoreElements()){
    NetworkInterface iface=ifaces.nextElement();
    if(!iface.isUp()||iface.isLoopback())continue;
    for(InterfaceAddress ia:iface.getInterfaceAddresses()){
     InetAddress bcast=ia.getBroadcast();
     if(bcast instanceof Inet4Address)targets.add(bcast);
    }
   }
  }catch(Exception ignored){}
  try(DatagramSocket socket=new DatagramSocket()){
   socket.setBroadcast(true);
   socket.setSoTimeout(1200);
   byte[] ask=("SAHL-FIND "+fields[2]).getBytes(StandardCharsets.US_ASCII);
   for(int attempt=0;attempt<3;attempt++){
    BackupCancellation.check();
    for(InetAddress target:targets){
     try{socket.send(new DatagramPacket(ask,ask.length,target,port));}catch(IOException ignored){}
    }
    try{
     byte[] buffer=new byte[64];
     DatagramPacket reply=new DatagramPacket(buffer,buffer.length);
     socket.receive(reply);
     String text=new String(reply.getData(),0,reply.getLength(),StandardCharsets.US_ASCII).trim();
     if(!text.matches("SAHL-HERE [0-9]{1,5}"))continue;
     String found="SAHL1 "+reply.getAddress().getHostAddress()+":"+text.substring(10)+" "+fields[2]+" "+fields[3];
     parseEndpoint(found);
     return found;
    }catch(SocketTimeoutException ignored){/* Ask again. */}
   }
  }catch(Exception ignored){/* Not found on this network. */}
  return null;
 }

 /** Live transfer position for the progress bar (read by the screen while a file moves). */
 static volatile long moved,total;
 static volatile String current="";
 static void track(String name,long done,long size){current=name;moved=done;total=size;}

 static final class Changed extends IOException {}

 static final class HttpError extends IOException {
  final int status;
  HttpError(int status){super("The PC could not complete the request (HTTP "+status+").");this.status=status;}
 }

 private static void check(HttpURLConnection connection)throws IOException{
  int status=connection.getResponseCode();
  if(status==404||status==409||status==412)throw new Changed();
  if(status==401)throw new IOException("Pair again using the code on your PC.");
  if(status!=200)throw new HttpError(status);
 }
}
