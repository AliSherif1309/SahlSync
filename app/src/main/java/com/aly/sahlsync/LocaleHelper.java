package com.aly.sahlsync;

import android.content.Context;
import android.content.res.Configuration;
import java.util.Locale;

/** Applies the in-app language without changing the process or device locale. */
final class LocaleHelper {
 private LocaleHelper(){}
 static void applyDirection(android.app.Activity activity){
  activity.getWindow().getDecorView().setLayoutDirection(activity.getResources().getConfiguration().getLayoutDirection());
 }
 static Context localizedContext(Context base){
  String mode=Tr.language(base);
  if(!"ar".equals(mode)&&!"en".equals(mode))return base;
  Locale locale=Locale.forLanguageTag(mode);
  Configuration configuration=new Configuration(base.getResources().getConfiguration());
  configuration.setLocale(locale);
  configuration.setLayoutDirection(locale);
  return base.createConfigurationContext(configuration);
 }
}
