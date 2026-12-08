package com.aly.sahlsync;

import android.app.Activity;
import android.window.OnBackInvokedDispatcher;

/** Keeps platform predictive-back classes out of activity verification on older Android. */
final class Api33Back {
 private Api33Back(){}
 static void register(Activity activity){
  activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
   OnBackInvokedDispatcher.PRIORITY_DEFAULT,activity::finish);
 }
}
