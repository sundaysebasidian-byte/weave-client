using Weave.CloudProxyIdentity;

if(args.Length!=6){return 17;}
string role=args[0],root=args[1],nonce=args[2],testSid=args[3],runnerSid=args[4],exeHash=args[5];
try{
    if(role is not ("manager" or "guardian" or "worker")||!LeaseContract.Basic(nonce,testSid,runnerSid,exeHash))return 17;
    var directory=new ReceiptDirectory(root,nonce);
    string managed=typeof(IdentityWorker).Assembly.Location;
    string expectedManaged=Path.Combine(directory.Bin,"Weave.Windows.Core.Tests.dll");
    string managedHash=Environment.GetEnvironmentVariable("WEAVE_SYSTEM_PROXY_MANAGED_SHA256")??"";
    if(!string.Equals(Path.GetFullPath(managed),expectedManaged,StringComparison.OrdinalIgnoreCase)||
       !LeaseContract.SameHash(ReceiptDirectory.Sha(expectedManaged,128*1024*1024),managedHash))return 17;
    IdentityWorker.Admit(role,directory,nonce,testSid,runnerSid,exeHash);
    return role switch{
        "manager"=>await MixedProxyManager.Run(directory,nonce,testSid,exeHash),
        "guardian"=>await IdentityWorker.RunGuardian(directory,nonce,testSid,exeHash),
        "worker"=>await IdentityWorker.RunWorker(directory,nonce,testSid,exeHash),
        _=>17
    };
}catch(Exception error){Console.WriteLine("SYSTEM_PROXY_ADMISSION_RED "+error.GetType().Name);return 17;}
