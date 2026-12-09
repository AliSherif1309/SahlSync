package com.aly.sahlsync;

import android.content.Context;
import androidx.work.*;
import java.time.*;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

final class BackupSchedule {
 static String tag(String id){return "timed-schedule-"+id;}

 static long next(Instant after,ZoneId zone,int hour,int minute,int weekdays){
  LocalDate first=after.atZone(zone).toLocalDate();
  for(int day=0;day<=7;day++){
   LocalDate date=first.plusDays(day);
   if((weekdays&(1<<(date.getDayOfWeek().getValue()-1)))==0)continue;
   Instant candidate=date.atTime(hour,minute).atZone(zone).toInstant();
   if(candidate.isAfter(after))return candidate.toEpochMilli();
  }
  throw new IllegalArgumentException("Choose at least one weekday");
 }

 static Operation[] cancel(Context context,String id){
  WorkManager manager=WorkManager.getInstance(context);
  return new Operation[]{manager.cancelUniqueWork("scheduled-"+id),manager.cancelAllWorkByTag(tag(id))};
 }

 static void reconcile(Context context,JSONObject pair)throws Exception{
  if(!pair.optBoolean("enabled",true))return;
  if(pair.optBoolean("daily")){restore(context,pair);return;}
  String generation=pair.optString("scheduleGeneration");
  if(generation.isEmpty())return;
  for(WorkInfo work:WorkManager.getInstance(context).getWorkInfosByTag(tag(pair.optString("id"))).get()){
   if(!work.getTags().contains(generation))continue;
   if(!work.getState().isFinished())return;
   // A completed one-off schedule must not run again after every reboot.
   if(pair.optLong("scheduleInterval")==0&&pair.optInt("scheduleDays")==0&&work.getState()==WorkInfo.State.SUCCEEDED)return;
  }
  restore(context,pair);
 }

 static void restore(Context context,JSONObject pair)throws Exception{
  if(!pair.optBoolean("enabled",true))return;
  if(pair.optBoolean("daily")){
   BackupWorker.enqueue(context,pair,true);
   return;
  }
  if(pair.optString("scheduleGeneration").isEmpty())return;
  long now=System.currentTimeMillis();
  long interval=pair.optLong("scheduleInterval");
  int days=pair.optInt("scheduleDays");
  long due=interval>0?now+interval:days==0?pair.optLong("scheduleDate")
   :next(Instant.ofEpochMilli(now),ZoneId.systemDefault(),pair.getInt("scheduleHour"),pair.getInt("scheduleMinute"),days);
  enqueue(context,pair,Math.max(now,due)).getResult().get();
 }

 static Operation enqueue(Context context,JSONObject pair,long due){
  String id=pair.optString("id");
  String generation=pair.optString("scheduleGeneration");
  Data input=new Data.Builder().putString("pair",id).putString("scheduleGeneration",generation)
   .putLong("scheduleDue",due).build();
  OneTimeWorkRequest request=new OneTimeWorkRequest.Builder(BackupWorker.class)
   .addTag(tag(id)).addTag(generation).setInputData(input)
   .setInitialDelay(Math.max(0,due-System.currentTimeMillis()),TimeUnit.MILLISECONDS)
   .setConstraints(BackupWorker.constraints(pair)).build();
  return WorkManager.getInstance(context).enqueueUniqueWork(tag(id)+"-"+generation+"-"+due,
   ExistingWorkPolicy.KEEP,request);
 }
}
