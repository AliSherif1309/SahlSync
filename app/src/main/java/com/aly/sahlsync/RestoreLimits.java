package com.aly.sahlsync;

import java.io.*;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Limits apply to bytes actually read, including when ZIP headers omit or misstate sizes. */
final class RestoreLimits {
 static final int MAX_ENTRIES=10000,MAX_APP_LIST_BYTES=4*1024*1024;
 static final long MAX_ENTRY_BYTES=64L*1024*1024,MAX_TOTAL_BYTES=512L*1024*1024;

 static byte[] readAppList(InputStream in)throws IOException{
  if(in==null)throw new IOException("Could not open app list.");
  ByteArrayOutputStream out=new ByteArrayOutputStream();
  byte[] buffer=new byte[8192];int count,total=0;
  while((count=in.read(buffer))!=-1){
   total+=count;
   if(total>MAX_APP_LIST_BYTES)throw new IOException("App list is too large.");
   out.write(buffer,0,count);
  }
  return out.toByteArray();
 }

 static void extract(InputStream input,File target)throws IOException{
  if(input==null)throw new IOException("Could not open backup.");
  String root=target.getCanonicalPath()+File.separator;
  Set<String> seen=new HashSet<>();
  long total=0;int entries=0;
  try(ZipInputStream zip=new ZipInputStream(new BufferedInputStream(input))){
   ZipEntry entry;byte[] buffer=new byte[65536];
   while((entry=zip.getNextEntry())!=null){
    if(++entries>MAX_ENTRIES)throw new IOException("Backup has too many entries.");
    File file=new File(target,entry.getName());
    String path=file.getCanonicalPath();
    if(!path.startsWith(root)||!seen.add(path))throw new IOException("Unsafe or duplicate backup entry.");
    if(entry.isDirectory()){
     if(!file.isDirectory()&&!file.mkdirs())throw new IOException("Could not create restore folder.");
     continue;
    }
    File parent=file.getParentFile();
    if(!parent.isDirectory()&&!parent.mkdirs())throw new IOException("Could not create restore folder.");
    long size=0;
    try(OutputStream out=new FileOutputStream(file)){
     int count;
     while((count=zip.read(buffer))!=-1){
      size+=count;total+=count;
      if(size>MAX_ENTRY_BYTES||total>MAX_TOTAL_BYTES)throw new IOException("Backup exceeds restore size limits.");
      out.write(buffer,0,count);
     }
    }
   }
  }
 }
}
