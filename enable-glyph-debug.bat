@echo off
setlocal
set "ADB=C:\Programs\AndroidSDK\platform-tools\adb.exe"
if not exist "%ADB%" set "ADB=adb"
echo Enabling Nothing Glyph SDK debug mode (auto-disables after 48 hours)...
"%ADB%" shell settings put global nt_glyph_interface_debug_enable 1
echo Done. Reopen the launcher if the Glyph button was not ready.
pause
