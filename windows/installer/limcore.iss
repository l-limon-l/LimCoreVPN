; LimCore's Windows installer (Inno Setup 6.7 or newer) for the Qt app, built by windows\package.ps1.
; Like Happ's: installed for the whole machine into Program Files with one UAC prompt,
; which also sets up the LimCore service, so TUN works later without asking again.
;
; Defines passed by package.ps1: AppVersion, SourceDir (LimCore.exe, Qt and resources\), OutputDir, IconFile.
; The AppId is the Compose app's, so this installer updates it in place.

#ifndef AppVersion
  #define AppVersion "0.0.0"
#endif

; The dark theme (6.6) and the page colour (6.7) below.
#if Ver < EncodeVer(6, 7, 0)
  #error LimCore's installer needs Inno Setup 6.7 or newer
#endif

[Setup]
AppId={{6F3E2A41-8C7B-4D55-9A0E-3B1F7C2D9E84}
AppName=LimCore
AppVersion={#AppVersion}
AppVerName=LimCore {#AppVersion}
AppPublisher=LimCore
AppPublisherURL=https://github.com/l-limon-l/LimCore-Desktop
AppSupportURL=https://github.com/l-limon-l/LimCore-Desktop
AppUpdatesURL=https://github.com/l-limon-l/LimCore-Desktop
DefaultDirName={autopf}\LimCore
DefaultGroupName=LimCore
DisableProgramGroupPage=yes
UsePreviousTasks=yes
PrivilegesRequired=admin
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
OutputDir={#OutputDir}
OutputBaseFilename=LimCore-Setup-{#AppVersion}
SetupIconFile={#IconFile}
UninstallDisplayIcon={app}\LimCore.exe
UninstallDisplayName=LimCore {#AppVersion}
Compression=lzma2/ultra64
SolidCompression=yes
; In the app's look: Windows 11 controls, light or dark as Windows is, on the app's panel
; colour, with its logo; pictures drawn by installer\make_images.py.
WizardStyle=modern dynamic windows11 hidebevels includetitlebar
WizardBackColor=#F4F4F4
WizardBackColorDynamicDark=#161616
WizardImageFile=images\side-light-*.png
WizardImageFileDynamicDark=images\side-dark-*.png
WizardSmallImageFile=images\small-*.png
WizardSmallImageFileDynamicDark=images\small-*.png
; A running LimCore is closed (and started again afterwards) so its files can be replaced.
CloseApplications=yes
RestartApplications=no
VersionInfoVersion={#AppVersion}
VersionInfoProductName=LimCore
VersionInfoDescription=LimCore Setup

[Languages]
Name: "russian"; MessagesFile: "compiler:Languages\Russian.isl"
Name: "english"; MessagesFile: "compiler:Default.isl"

[CustomMessages]
russian.InstallingService=Установка службы LimCore…
english.InstallingService=Installing the LimCore service…
russian.LaunchLimCore=Запустить LimCore после установки
english.LaunchLimCore=Launch LimCore after installing
russian.Shortcuts=Дополнительные ярлыки:
english.Shortcuts=Shortcuts:
russian.DesktopShortcut=Создать ярлык на рабочем столе
english.DesktopShortcut=Create a desktop shortcut
russian.StartMenuShortcut=Создать ярлык в меню Пуск
english.StartMenuShortcut=Create a Start menu shortcut
russian.AfterInstall=Параметры после установки:
english.AfterInstall=After installing:
russian.ResetSettings=Сбросить кэш и настройки после установки (подписки и серверы останутся)
english.ResetSettings=Reset the cache and settings after installing (subscriptions and servers stay)
russian.RemoveData=Удалить также подписки, серверы и настройки LimCore?%n%nЕсли вы собираетесь установить LimCore снова, нажмите «Нет» — всё останется на месте.
english.RemoveData=Also remove LimCore's subscriptions, servers and settings?%n%nIf you are going to install LimCore again, choose No to keep them.

[Tasks]
; As on Happ's page: shortcuts, then what happens after installing.
Name: "desktopicon"; Description: "{cm:DesktopShortcut}"; GroupDescription: "{cm:Shortcuts}"
Name: "startmenuicon"; Description: "{cm:StartMenuShortcut}"; GroupDescription: "{cm:Shortcuts}"
Name: "resetsettings"; Description: "{cm:ResetSettings}"; GroupDescription: "{cm:AfterInstall}"; Flags: unchecked
Name: "launch"; Description: "{cm:LaunchLimCore}"; GroupDescription: "{cm:AfterInstall}"

[Files]
; LimCore.exe, Qt's libraries and QML modules, the MSVC runtime and resources\ (core, Wintun, geo data).
Source: "{#SourceDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{autoprograms}\LimCore"; Filename: "{app}\LimCore.exe"; Tasks: startmenuicon
Name: "{autodesktop}\LimCore"; Filename: "{app}\LimCore.exe"; Tasks: desktopicon

[Registry]
; limcore:// links (and the app's own deep links) open LimCore.
Root: HKA; Subkey: "Software\Classes\limcore"; ValueType: string; ValueName: ""; ValueData: "URL:LimCore"; Flags: uninsdeletekey
Root: HKA; Subkey: "Software\Classes\limcore"; ValueType: string; ValueName: "URL Protocol"; ValueData: ""
Root: HKA; Subkey: "Software\Classes\limcore\DefaultIcon"; ValueType: string; ValueName: ""; ValueData: "{app}\LimCore.exe,0"
Root: HKA; Subkey: "Software\Classes\limcore\shell\open\command"; ValueType: string; ValueName: ""; ValueData: """{app}\LimCore.exe"" ""%1"""

[Run]
; The service (as Happ's happd): copies the core into Program Files\LimCore\core and starts it.
Filename: "{app}\resources\limcore-core.exe"; Parameters: "-install ""{app}\resources"""; StatusMsg: "{cm:InstallingService}"; Flags: runhidden waituntilterminated
; The "launch" task starts LimCore after Finish ([Code] below).
; A silent update from inside the app has no last page: the app starts again right away.
Filename: "{app}\LimCore.exe"; Flags: nowait runasoriginaluser; Check: WizardSilent

[InstallDelete]
; The Compose app's Java image, replaced by this one.
Type: filesandordirs; Name: "{app}\app"
Type: filesandordirs; Name: "{app}\runtime"
; "Reset the cache and settings": the app's settings and logs; subscriptions and servers stay.
; Not in silent updates: the remembered choice would reset settings on every update.
Type: files; Name: "{userappdata}\LimCore\settings.json"; Tasks: resetsettings; Check: not WizardSilent
Type: filesandordirs; Name: "{userappdata}\LimCore\logs"; Tasks: resetsettings; Check: not WizardSilent

[UninstallRun]
Filename: "{sys}\taskkill.exe"; Parameters: "/IM LimCore.exe /F"; Flags: runhidden; RunOnceId: "StopApp"
Filename: "{autopf}\LimCore\core\limcore-core.exe"; Parameters: "-uninstall"; Flags: runhidden waituntilterminated; RunOnceId: "RemoveService"

[UninstallDelete]
Type: filesandordirs; Name: "{app}\core"

[Code]
var
  LaunchAfterFinish: Boolean;

// "Launch LimCore" is chosen with the other tasks, but runs only once Finish is pressed: the
// choice is noted when the files are in place and acted on as Setup closes.
procedure CurStepChanged(CurStep: TSetupStep);
begin
  if CurStep = ssPostInstall then
    LaunchAfterFinish := WizardIsTaskSelected('launch') and not WizardSilent;
end;

procedure DeinitializeSetup();
var
  Code: Integer;
begin
  if LaunchAfterFinish then
    ExecAsOriginalUser(ExpandConstant('{app}\LimCore.exe'), '', '', SW_SHOWNORMAL, ewNoWait, Code);
end;

// Uninstalling asks whether to remove the user's data as well (subscriptions, servers, settings,
// logs, traffic in %APPDATA%\LimCore; the service's logs and geo files in %ProgramData%\LimCore).
// No by default, and kept in silent uninstalls.
procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
begin
  if (CurUninstallStep = usPostUninstall) and not UninstallSilent then
    if MsgBox(CustomMessage('RemoveData'), mbConfirmation, MB_YESNO or MB_DEFBUTTON2) = IDYES then
    begin
      DelTree(ExpandConstant('{userappdata}\LimCore'), True, True, True);
      DelTree(ExpandConstant('{commonappdata}\LimCore'), True, True, True);
    end;
end;
