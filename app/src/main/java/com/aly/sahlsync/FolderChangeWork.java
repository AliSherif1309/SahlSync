package com.aly.sahlsync;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.work.*;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** A debounced request is claimed when a worker begins. A late edit gets one new request. */
final class FolderChangeWork {
 private static final String TICKET="folderChangeTicket";

 static final class Target {
  final String id,tag;
  final boolean lan;
  final Constraints constraints;
  Target(String id,boolean lan,Constraints constraints){
   this.id=id;this.lan=lan;this.constraints=constraints;
   tag=tag(id,lan);
  }
 }

 static final class Generation {
  final long dirty,pending,completed;
  Generation(long dirty,long pending,long completed){this.dirty=dirty;this.pending=pending;this.completed=completed;}
  Generation changed(){
   long next=dirty+1;
   return new Generation(next,pending==0?next:pending,completed);
  }
  Generation begin(long ticket){
   return ticket!=0&&pending==ticket?new Generation(dirty,0,completed):this;
  }
  Generation complete(long start){
   return new Generation(dirty,pending,Math.max(start,completed));
  }
  boolean alreadyCovered(long ticket){return ticket!=0&&ticket<=completed&&dirty<=completed;}
  boolean needsFollowUp(long start){return dirty>start;}
 }

 static Target cloud(JSONObject pair){return new Target(pair.optString("id"),false,BackupWorker.constraints(pair));}
 static Target lan(LanPairs.Pair pair){return new Target(pair.id,true,LanWorker.constraints(pair));}
 static String tag(String id,boolean lan){return (lan?"lan":"cloud")+"-folder-change-"+id;}
 static boolean triggered(Data input){return input.getLong(TICKET,0)!=0;}

 static synchronized Operation changed(Context context,Target target){
  Generation generation=load(context,target.tag).changed();
  save(context,target.tag,generation);
  return enqueue(context,target,generation.pending);
 }

 /** Returns the latest generation at the start of the scan, or -1 if this request is already covered. */
 static synchronized long begin(Context context,Target target,Data input){
  long ticket=input.getLong(TICKET,0);
  Generation before=load(context,target.tag),after=before.begin(ticket);
  if(before!=after)save(context,target.tag,after);
  return after.alreadyCovered(ticket)?-1:after.dirty;
 }

 static synchronized void finish(Context context,Target target,long start,boolean successful){
  Generation generation=load(context,target.tag);
  if(successful){
   generation=generation.complete(start);
   save(context,target.tag,generation);
  }
  if(generation.needsFollowUp(start)){
   if(generation.pending==0){
    generation=new Generation(generation.dirty,generation.dirty,generation.completed);
    save(context,target.tag,generation);
   }
   try{enqueue(context,target,generation.pending).getResult().get(5,TimeUnit.SECONDS);}
   catch(Exception error){android.util.Log.w("SahlSync","Could not confirm the follow-up folder sync.",error);}
  }
 }

 static synchronized void reset(Context context,String id,boolean lan){
  String tag=tag(id,lan);
  Generation old=load(context,tag);
  save(context,tag,new Generation(old.dirty,0,old.dirty));
 }

 private static Operation enqueue(Context context,Target target,long ticket){
  Class<? extends ListenableWorker> worker=target.lan?LanWorker.class:BackupWorker.class;
  Data input=new Data.Builder().putString("pair",target.id).putLong(TICKET,ticket).build();
  OneTimeWorkRequest request=new OneTimeWorkRequest.Builder(worker)
   .setInputData(input).setConstraints(target.constraints).addTag(target.tag)
   .setInitialDelay(2500,TimeUnit.MILLISECONDS).build();
  return WorkManager.getInstance(context).enqueueUniqueWork(target.tag+"-"+ticket,ExistingWorkPolicy.KEEP,request);
 }

 private static SharedPreferences prefs(Context context){return context.getSharedPreferences("folder-changes",Context.MODE_PRIVATE);}
 private static Generation load(Context context,String tag){
  SharedPreferences p=prefs(context);
  return new Generation(p.getLong(tag+".dirty",0),p.getLong(tag+".pending",0),p.getLong(tag+".completed",0));
 }
 private static void save(Context context,String tag,Generation generation){
  if(!prefs(context).edit().putLong(tag+".dirty",generation.dirty).putLong(tag+".pending",generation.pending)
   .putLong(tag+".completed",generation.completed).commit())
   throw new IllegalStateException("Could not save the folder-change generation");
 }
}
