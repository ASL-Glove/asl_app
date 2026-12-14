# Phone gesture development and testing

The display recognizes these phone motions:

- Hold the phone screen-up: insert a space.
- Hold the phone screen-down: delete the last character.
- Shake the phone back and forth: clear the caption.

You can test these gestures on an Android phone without connecting the glove:

1. Open the app and choose **Try gestures without a glove**.
2. Rotate the phone to landscape and check that the display says **Phone motion sensor active**.
3. Tap **Add sample text** to put `HELLO` in the caption.
4. Turn the phone screen-up and hold it steady to add a space.
5. Turn the phone screen-down and hold it steady to delete one character.
6. Shake the phone back and forth to clear the caption.

The display stays on while this screen is open. An external keyboard can also
append A–Z letters in the demo; keyboard input does not simulate phone motion.
The gesture detector's orientation, shake, and caption-edit behavior is covered
by local unit tests. Run them with:

```bash
./gradlew testDebugUnitTest
```

Building or running the app requires an Android SDK. To test the gestures, use
an Android device with an accelerometer; no glove or Bluetooth connection is
needed.
