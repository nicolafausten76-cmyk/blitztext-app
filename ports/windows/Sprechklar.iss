[Setup]
AppId=Sprechklar.Windows
AppName=Sprechklar
AppVersion={#AppVersion}
DefaultDirName={localappdata}\Programs\Sprechklar
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
DisableProgramGroupPage=yes
UninstallDisplayIcon={app}\Sprechklar.exe
OutputBaseFilename=Sprechklar-Setup-x64
Compression=zip
SolidCompression=no
WizardStyle=modern

[Languages]
Name: "de"; MessagesFile: "compiler:Languages\German.isl"

[Files]
Source: "..\dist\Sprechklar\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{userprograms}\Sprechklar"; Filename: "{app}\Sprechklar.exe"
