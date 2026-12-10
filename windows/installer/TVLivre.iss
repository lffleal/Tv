; Instalador da TV Livre para Windows (Inno Setup 6).
; O GitHub Actions passa /DAppVersion=x.y.z e /DSourceDir=<pasta publicada>.

#ifndef AppVersion
  #define AppVersion "0.0.0"
#endif
#ifndef SourceDir
  #define SourceDir "..\TVLivre\bin\publish"
#endif

[Setup]
AppId={{6B7C2E4A-6E1D-4C55-9C2F-7B1E7A0F5D11}
AppName=TV Livre
AppVersion={#AppVersion}
AppVerName=TV Livre {#AppVersion}
AppPublisher=lffleal
AppPublisherURL=https://github.com/lffleal/tv-livre
DefaultDirName={autopf}\TV Livre
DefaultGroupName=TV Livre
DisableProgramGroupPage=yes
; Instala só para este utilizador: não pede palavra-passe de administrador.
PrivilegesRequired=lowest
PrivilegesRequiredOverridesAllowed=dialog
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
OutputBaseFilename=TVLivre-Setup
SetupIconFile=..\TVLivre\Assets\tvlivre.ico
UninstallDisplayIcon={app}\TVLivre.exe
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
CloseApplications=yes

[Languages]
Name: "pt"; MessagesFile: "compiler:Languages\Portuguese.isl"

[Tasks]
Name: "desktopicon"; Description: "Criar um atalho no ambiente de trabalho"; GroupDescription: "Atalhos:"

[Files]
Source: "{#SourceDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{group}\TV Livre"; Filename: "{app}\TVLivre.exe"
Name: "{autodesktop}\TV Livre"; Filename: "{app}\TVLivre.exe"; Tasks: desktopicon

[Run]
Filename: "{app}\TVLivre.exe"; Description: "Abrir a TV Livre"; Flags: nowait postinstall skipifsilent
