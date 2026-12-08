package com.aly.sahlsync;

import static org.junit.Assert.*;
import java.io.*;
import java.nio.file.Files;
import java.util.zip.*;
import org.junit.Test;

public class RestoreLimitsTest {
 private byte[] zip(String name,int size)throws Exception{
  ByteArrayOutputStream bytes=new ByteArrayOutputStream();
  try(ZipOutputStream out=new ZipOutputStream(bytes)){
   out.putNextEntry(new ZipEntry(name));
   byte[] chunk=new byte[8192];
   while(size>0){int count=Math.min(size,chunk.length);out.write(chunk,0,count);size-=count;}
   out.closeEntry();
  }
  return bytes.toByteArray();
 }
 @Test public void rejectsTraversal()throws Exception{
  File dir=Files.createTempDirectory("restore-test").toFile();
  try{RestoreLimits.extract(new ByteArrayInputStream(zip("../escape",1)),dir);fail();}
  catch(IOException expected){assertTrue(expected.getMessage().contains("Unsafe"));}
 }
 @Test public void rejectsOversizedExtractedEntry()throws Exception{
  File dir=Files.createTempDirectory("restore-test").toFile();
  try{RestoreLimits.extract(new ByteArrayInputStream(zip("data",(int)RestoreLimits.MAX_ENTRY_BYTES+1)),dir);fail();}
  catch(IOException expected){assertTrue(expected.getMessage().contains("size limits"));}
 }
 @Test public void rejectsOversizedAppList()throws Exception{
  try{RestoreLimits.readAppList(new ByteArrayInputStream(new byte[RestoreLimits.MAX_APP_LIST_BYTES+1]));fail();}
  catch(IOException expected){assertTrue(expected.getMessage().contains("too large"));}
 }
}
