[Setup]
AppId={{8F3B4D21-6C7E-4A92-9B10-3E5D7A2F1C08}
AppName=PortalKeeper
AppVersion=0.2.0
AppPublisher=aoe1920
AppCopyright=© 2027 aoe1920
DefaultDirName={localappdata}\Programs\PortalKeeper
DefaultGroupName=PortalKeeper
PrivilegesRequired=lowest
OutputDir=..\dist\installer
OutputBaseFilename=PortalKeeper-Native-Setup
SetupIconFile=..\assets\portal_keeper.ico
UninstallDisplayIcon={app}\PortalKeeper.exe
InfoAfterFile=install_done.txt
Compression=lzma2
SolidCompression=yes
WizardStyle=modern
CloseApplications=yes

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "autostart"; Description: "Start PortalKeeper automatically when Windows starts"; Flags: unchecked

[Files]
Source: "..\dist\PortalKeeperNative\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{group}\PortalKeeper"; Filename: "{app}\PortalKeeper.exe"; IconFilename: "{app}\assets\portal_keeper.ico"
Name: "{group}\Uninstall PortalKeeper"; Filename: "{uninstallexe}"

[Registry]
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueType: string; ValueName: "PortalKeeper"; ValueData: """{app}\PortalKeeper.exe"""; Flags: uninsdeletevalue; Tasks: autostart

[Run]
Filename: "{app}\PortalKeeper.exe"; Description: "Launch PortalKeeper now"; Flags: nowait postinstall skipifsilent

[UninstallDelete]
Type: filesandordirs; Name: "{app}\logs"
