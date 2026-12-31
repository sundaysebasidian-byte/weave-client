#ifndef BuildId
  #error BuildId must identify the exact source commit.
#endif
#if VER < 0x06070000
  #error Inno Setup 6.7 or later is required.
#endif

[Setup]
AppId={{C6EC73B9-A01E-493F-A9E3-BC1747C219F1}
AppName=Weave
AppVersion=0.5.11
VersionInfoVersion=0.5.11.0
VersionInfoProductTextVersion=0.5.11
AppVerName=Weave Windows 0.5.11
DefaultDirName={autopf}\Weave
; Fresh installs may choose the folder; upgrades keep the folder the service is registered in.
UsePreviousAppDir=yes
DisableDirPage=auto
AllowUNCPath=no
AllowNetworkDrive=no
AllowRootDirectory=no
AppendDefaultDirName=yes
DefaultGroupName=Weave
DisableProgramGroupPage=yes
UsePreviousGroup=no
AllowNoIcons=no
PrivilegesRequired=admin
ArchitecturesAllowed=x64os
ArchitecturesInstallIn64BitMode=x64os
MinVersion=10.0.19041
OutputDir=artifacts\installer
#ifdef SyntheticServiceFailure
OutputBaseFilename=Weave-Windows-synthetic-failure-test
#else
OutputBaseFilename=Weave-Windows-0.5.11-x64-Setup
#endif
Compression=lzma2
SolidCompression=yes
WizardStyle=modern
UninstallDisplayIcon={code:GetReleaseDir}\Weave.Windows.exe
SetupIconFile=src\Weave.Windows\Assets\Weave.ico
CloseApplications=yes
UsedUserAreasWarning=no
RestartApplications=no

[Files]
; Setup extracts this native, statically linked boundary into its protected temp directory.
Source: "artifacts\setup\Weave.Setup.exe"; Flags: dontcopy
Source: "artifacts\setup\Weave.Setup.exe"; DestDir: "{app}\setup"; Flags: ignoreversion
#ifdef SyntheticServiceFailure
Source: "artifacts\x64\*"; DestDir: "{code:GetReleaseDir}"; Excludes: "service\Weave.Core.Service.exe"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "artifacts\setup\Weave.Setup.exe"; DestDir: "{code:GetReleaseDir}\service"; DestName: "Weave.Core.Service.exe"; Flags: ignoreversion
#else
Source: "artifacts\x64\*"; DestDir: "{code:GetReleaseDir}"; Flags: ignoreversion recursesubdirs createallsubdirs
#endif

[Registry]
; Weave adds this entry itself when the user turns on starting after sign-in; setup only removes it again.
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueType: none; ValueName: "Weave"; Flags: uninsdeletevalue dontcreatekey

[Icons]
Name: "{group}\Weave"; Filename: "{code:GetReleaseDir}\Weave.Windows.exe"; WorkingDir: "{code:GetReleaseDir}"
Name: "{autodesktop}\Weave"; Filename: "{code:GetReleaseDir}\Weave.Windows.exe"; WorkingDir: "{code:GetReleaseDir}"

[Run]
Filename: "{code:GetReleaseDir}\Weave.Windows.exe"; WorkingDir: "{code:GetReleaseDir}"; Description: "Launch Weave"; Check: ManualLaunchOffered; Flags: postinstall nowait skipifsilent unchecked runasoriginaluser

[Code]
var
  ReleaseId: String;
  Attempt: Integer;
  TransactionStarted: Boolean;
  TransactionCommitted: Boolean;
  LastOperationError: String;
  MaintenanceMutex: THandle;
  InstallationError: String;
  UpdateMode: Boolean;

function CreateMaintenanceMutex(Attributes: THandle; InitialOwner: Integer; Name: String): THandle;
  external 'CreateMutexW@kernel32.dll stdcall';
function CloseMaintenanceMutex(Handle: THandle): Integer;
  external 'CloseHandle@kernel32.dll stdcall';

function AcquireMaintenanceMutex: Boolean;
var
  ErrorCode: LongInt;
begin
  // The same atomic existence lock covers both setup and uninstall, across user sessions.
  MaintenanceMutex := CreateMaintenanceMutex(0, 0, 'Global\WeaveMachineSetup');
  ErrorCode := DLLGetLastError;
  Result := (MaintenanceMutex <> 0) and (ErrorCode <> 183);
  if not Result then begin
    if MaintenanceMutex <> 0 then CloseMaintenanceMutex(MaintenanceMutex);
    MaintenanceMutex := 0;
    SuppressibleMsgBox('Weave maintenance is already running or its lock is unavailable. Close the other installer or uninstaller, then retry.' + #13#10 + SysErrorMessage(ErrorCode), mbError, MB_OK, IDOK);
  end;
end;

// The core service runs as SYSTEM, so the folder must be a dedicated "Weave" folder that ordinary users cannot alter.
// The native setup re-checks ownership and ACLs of the folder and every parent and refuses an unsafe choice.
function NextButtonClick(CurPageID: Integer): Boolean;
var
  Dir, Lower: String;
begin
  Result := True;
  if CurPageID <> wpSelectDir then Exit;
  Dir := RemoveBackslashUnlessRoot(WizardDirValue);
  Lower := Lowercase(Dir);
  if CompareText(ExtractFileName(Dir), 'Weave') <> 0 then begin
    SuppressibleMsgBox('Choose a dedicated folder named Weave, for example D:\Weave.', mbError, MB_OK, IDOK);
    Result := False;
  end
  else if (Pos(Lowercase(ExpandConstant('{win}')) + '\', Lower + '\') = 1) or
          (Pos(Lowercase(ExpandConstant('{commonappdata}')) + '\', Lower + '\') = 1) or
          (Pos(Lowercase(ExtractFileDir(GetEnv('USERPROFILE'))) + '\', Lower + '\') = 1) then begin
    SuppressibleMsgBox('Windows, ProgramData and user folders cannot hold Weave; ordinary users can change files there.', mbError, MB_OK, IDOK);
    Result := False;
  end;
end;

function InitializeSetup: Boolean;
var
  I: Integer;
begin
  for I := 1 to ParamCount do
    if CompareText(ParamStr(I), '/WEAVEUPDATE') = 0 then UpdateMode := True;
  Result := AcquireMaintenanceMutex;
end;

function InitializeUninstall: Boolean;
begin
  Result := AcquireMaintenanceMutex;
end;

procedure DeinitializeUninstall;
begin
  if MaintenanceMutex <> 0 then CloseMaintenanceMutex(MaintenanceMutex);
end;

function GetReleaseId: String;
begin
  if ReleaseId = '' then
    ReleaseId := '{#BuildId}-' + Copy(Lowercase(GetSHA256OfString(ExpandConstant('{tmp}') + IntToStr(Attempt))), 1, 16);
  Result := ReleaseId;
end;

function GetReleaseDir(Param: String): String;
begin
  Result := ExpandConstant('{app}\versions\') + GetReleaseId;
end;

function SetupOperation(Operation, Helper, Id: String): Boolean;
var
  Code, I: Integer;
  Output: TExecOutput;
begin
  LastOperationError := '';
  Result := ExecAndCaptureOutput(Helper,
    Operation + ' "' + ExpandConstant('{app}') + '" "' + Id + '"',
    ExtractFileDir(Helper), SW_HIDE, ewWaitUntilTerminated, Code, Output);
  for I := 0 to GetArrayLength(Output.StdOut) - 1 do Log(Output.StdOut[I]);
  for I := 0 to GetArrayLength(Output.StdErr) - 1 do begin
    Log(Output.StdErr[I]);
    LastOperationError := LastOperationError + Output.StdErr[I] + #13#10;
  end;
  Result := Result and (Code = 0) and not Output.Error;
  if not Result and (LastOperationError = '') then
    LastOperationError := 'Weave service setup failed (' + IntToStr(Code) + '). Existing files were retained.';
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
begin
  if CompareText(ExpandConstant('{group}'), ExpandConstant('{commonprograms}\Weave')) <> 0 then begin
    Result := 'Weave requires its fixed machine Start Menu folder.';
    Exit;
  end;
  ExtractTemporaryFile('Weave.Setup.exe');
  Attempt := Attempt + 1;
  ReleaseId := '';
  TransactionStarted := True;
  if SetupOperation('begin', ExpandConstant('{tmp}\Weave.Setup.exe'), GetReleaseId) then Result := ''
  else begin
    Result := LastOperationError;
    if CompareText(ExpandConstant('{app}'), ExpandConstant('{autopf}\Weave')) <> 0 then
      Result := Result + #13#10 + 'The chosen folder or one of its parents can be changed by ordinary users. Choose a new folder such as D:\Weave, or the default Program Files location.';
  end;
end;

procedure RegisterExtraCloseApplicationsResources;
var
  Entry: TFindRec;
  Path: String;
begin
  if FindFirst(ExpandConstant('{app}\versions\*'), Entry) then begin
    try
      repeat
        if (Entry.Attributes and FILE_ATTRIBUTE_DIRECTORY) <> 0 then begin
          Path := ExpandConstant('{app}\versions\') + Entry.Name + '\Weave.Windows.exe';
          if FileExists(Path) then begin
#if VER >= 0x07000000
            RegisterExtraCloseApplicationsResource(Path);
#else
            RegisterExtraCloseApplicationsResource(True, Path);
#endif
          end;
        end;
      until not FindNext(Entry);
    finally
      FindClose(Entry);
    end;
  end;
end;

procedure RecoverAfterFailure;
var
  OriginalError: String;
begin
  OriginalError := LastOperationError;
  if SetupOperation('rollback', ExpandConstant('{tmp}\Weave.Setup.exe'), GetReleaseId) then
    TransactionStarted := False
  else OriginalError := OriginalError + #13#10 + 'Recovery is pending: ' + LastOperationError;
  InstallationError := OriginalError;
  Log(InstallationError);
  SuppressibleMsgBox(InstallationError, mbError, MB_OK, IDOK);
end;

function ManualLaunchOffered: Boolean;
begin
  Result := TransactionCommitted and not UpdateMode;
end;

function GetCustomSetupExitCode: Integer;
begin
  // Inno handles exceptions in ssPostInstall/ssDone without failing the exit code.
  if TransactionCommitted then Result := 0 else Result := 1;
end;

procedure CurPageChanged(CurPageID: Integer);
begin
  if (CurPageID = wpFinished) and not TransactionCommitted then begin
    WizardForm.FinishedLabel.Caption := 'Weave installation failed.' + #13#10 + InstallationError;
    WizardForm.RunList.Visible := False;
  end;
end;

procedure CurStepChanged(CurStep: TSetupStep);
var
  Code: Integer;
  Helper: String;
begin
  if CurStep = ssPostInstall then begin
    if not SetupOperation('activate', ExpandConstant('{tmp}\Weave.Setup.exe'), GetReleaseId) then begin
      RecoverAfterFailure;
      Exit;
    end;
    if not SetupOperation('commit', ExpandConstant('{tmp}\Weave.Setup.exe'), GetReleaseId) then begin
      RecoverAfterFailure;
      Exit;
    end;
    TransactionCommitted := True;
  end
  else if (CurStep = ssDone) and TransactionCommitted and UpdateMode and not WizardSilent then begin
    // The native helper checks its actual token, the active version and the protected executable path.
    Log('Weave update relaunch requested');
    Helper := ExpandConstant('{app}\setup\Weave.Setup.exe');
    try
      if ExecAsOriginalUser(Helper, 'relaunch "' + ExpandConstant('{app}') + '" "' + GetReleaseId + '"',
        ExtractFileDir(Helper), SW_HIDE, ewWaitUntilTerminated, Code) and (Code = 0) then Exit;
    except
      Log(GetExceptionMessage);
    end;
    SuppressibleMsgBox('Weave was updated. Open it again from the Start menu.', mbInformation, MB_OK, IDOK);
  end;
end;

procedure DeinitializeSetup;
begin
  if TransactionStarted and not TransactionCommitted then begin
    if not SetupOperation('rollback', ExpandConstant('{tmp}\Weave.Setup.exe'), GetReleaseId) then
      Log('Recovery remains pending: ' + LastOperationError);
  end;
  if MaintenanceMutex <> 0 then CloseMaintenanceMutex(MaintenanceMutex);
end;

procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
begin
  if CurUninstallStep = usUninstall then begin
    if not SetupOperation('uninstall', ExpandConstant('{app}\setup\Weave.Setup.exe'), '-') then
      RaiseException(LastOperationError);
  end;
end;

// LocalAppData/Weave, ProgramData recovery files and unknown files are never removed here.
