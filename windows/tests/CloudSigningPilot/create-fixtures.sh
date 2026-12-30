#!/usr/bin/env bash
set -euo pipefail
umask 077
root="$1"
[[ -d "$root" && ! -L "$root" ]]
for n in 1 2; do
 ver="0.0.900$n"; dir="$root/fixture$n"; mkdir "$dir"
 cat > "$dir/Fixture.csproj" <<XML
<Project Sdk="Microsoft.NET.Sdk"><PropertyGroup><OutputType>Exe</OutputType><TargetFramework>net10.0</TargetFramework><AssemblyName>Weave.Synthetic.PE$n</AssemblyName><PlatformTarget>x64</PlatformTarget><UseAppHost>false</UseAppHost><ImplicitUsings>enable</ImplicitUsings><Version>$ver</Version><AssemblyVersion>$ver.0</AssemblyVersion><FileVersion>$ver.0</FileVersion><InformationalVersion>$ver</InformationalVersion><IncludeSourceRevisionInInformationalVersion>false</IncludeSourceRevisionInInformationalVersion></PropertyGroup></Project>
XML
 printf 'return %s;\n' "$n" > "$dir/Program.cs"
 echo '<configuration><packageSources><clear/></packageSources></configuration>' > "$dir/NuGet.Config"
 dotnet restore "$dir/Fixture.csproj" --configfile "$dir/NuGet.Config" --disable-parallel --disable-build-servers -m:1 -p:BuildInParallel=false
 dotnet build "$dir/Fixture.csproj" -c Release --no-restore --disable-build-servers -m:1 -p:BuildInParallel=false
 # Roslyn target Exe produces a real managed PE executable with .dll basename
 # when apphost is disabled; this fixture is never run.
 cp "$dir/bin/Release/net10.0/Weave.Synthetic.PE$n.dll" "$root/unsigned-$n.exe"
done
