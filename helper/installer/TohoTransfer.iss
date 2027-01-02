; Toho Transfer Windows installer (Inno Setup 6). Test branch only.
; Build: ISCC.exe TohoTransfer.iss  (expects ..\..\dist\TohoTransfer-Laptop.exe)
#define AppName "Toho Transfer"
#define AppVersion "1.3.25-test"
[Setup]
AppId={{8E4A2B10-7C3D-4E5F-9A1B-2C3D4E5F6A7B}
AppName={#AppName}
AppVersion={#AppVersion}
DefaultDirName={localappdata}\TohoTransfer
DefaultGroupName={#AppName}
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
OutputBaseFilename=TohoTransfer-Setup
Compression=lzma2
SolidCompression=yes
UninstallDisplayName={#AppName}
[Tasks]
Name: "autostart"; Description: "Start Toho Transfer when Windows starts"; Flags: unchecked
Name: "desktopicon"; Description: "Desktop shortcut"; Flags: unchecked
[Files]
Source: "..\..\dist\TohoTransfer-Laptop.exe"; DestDir: "{app}"; Flags: ignoreversion
[Icons]
Name: "{group}\{#AppName}"; Filename: "{app}\TohoTransfer-Laptop.exe"
Name: "{userdesktop}\{#AppName}"; Filename: "{app}\TohoTransfer-Laptop.exe"; Tasks: desktopicon
Name: "{userstartup}\{#AppName}"; Filename: "{app}\TohoTransfer-Laptop.exe"; Parameters: "-quiet"; Tasks: autostart
[Run]
; Firewall: private profile only, never public. One Windows admin prompt.
Filename: "netsh.exe"; Parameters: "advfirewall firewall add rule name=""Toho Transfer"" dir=in action=allow program=""{app}\TohoTransfer-Laptop.exe"" profile=private enable=yes"; Verb: runas; Flags: waituntilterminated runhidden; StatusMsg: "Allowing Toho Transfer on your private network..."
Filename: "{app}\TohoTransfer-Laptop.exe"; Description: "Open Toho Transfer"; Flags: nowait postinstall skipifsilent
[UninstallRun]
Filename: "netsh.exe"; Parameters: "advfirewall firewall delete rule name=""Toho Transfer"""; Verb: runas; Flags: waituntilterminated runhidden; RunOnceId: "DelFw"
