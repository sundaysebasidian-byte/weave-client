fn main(){
    let mut args=std::env::args();
    let _=args.next();
    let Some(mode)=args.next() else {eprintln!("missing fixed validation case");std::process::exit(1);};
    if args.next().is_some(){eprintln!("unexpected validation argument");std::process::exit(1);}
    if let Err(error)=weave_linux_core_runtime_check::run_installed_validation_acceptance(&mode){
        eprintln!("WEAVE_INSTALLED_VALIDATION_FAILED {error}");
        std::process::exit(1);
    }
}
