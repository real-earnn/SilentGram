# Firebase Analytics / AdMob User Metrics — privacy notes

- Added `firebase-analytics` (BoM 34.19.0) so AdMob User Metrics / Ads ARPU can populate.
- Data collected by Analytics: app instance ID, device/advertising ID, app usage and ad
  interaction events (ad_impression/ad_click auto-logged by the Mobile Ads SDK).
- Play Data Safety must declare: Device or other IDs + App activity, collected, shared
  with Google for analytics/advertising, encrypted in transit.
- Privacy policy (silentgram.silenthost.site/privacy-policy/) must mention Firebase
  Analytics + AdMob measurement before this version is promoted to production.
- google-services.json must be re-downloaded after Google Analytics is enabled in the
  Firebase project (silentgram-3186f) so it contains the measurement ID; replace both
  TMessagesProj/ and TMessagesProj_App/ copies.
