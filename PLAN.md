# hoellenwecker implementation plan

1. Build the server with persistent run state, separate client and LAN HTTPS listeners, and Wake-on-LAN.
2. Install a Linux timer that checks in at boot and every minute. Shut down only after an authenticated response explicitly directs this boot to shut down.
3. Build the Android app and launcher widget. Configure the HTTPS origin and select an Android client certificate on the device. Monitor check-ins and schedule deadline reminders with renewal controls.
4. Add CI for state transitions, Android compilation, and the container build. Publish the APK and a multi-architecture container when a release tag is pushed.
5. Document configuration and test the connection and power cycle on the deployed hardware.
