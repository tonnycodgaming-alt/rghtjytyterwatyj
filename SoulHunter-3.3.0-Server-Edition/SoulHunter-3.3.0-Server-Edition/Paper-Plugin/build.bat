@echo off
where java >nul 2>nul || (echo A Java 25+ runtime is required.& exit /b 1)
where javac >nul 2>nul || (echo A JDK 25+ is required. A runtime-only Java install is not enough.& exit /b 1)
for /f "tokens=2" %%v in ('javac -version 2^>^&1') do set JAVAC_VERSION=%%v
for /f "tokens=1 delims=." %%v in ("%JAVAC_VERSION%") do set JAVAC_MAJOR=%%v
if not defined JAVAC_MAJOR (echo Could not determine javac version.& exit /b 1)
if %JAVAC_MAJOR% LSS 25 (echo JDK 25 or newer is required; found %JAVAC_VERSION%.& exit /b 1)
where mvn >nul 2>nul || (echo Maven 3.9+ is required. Install Maven and add its bin folder to PATH.& exit /b 1)
echo Java runtime:
java -version
echo Java compiler:
javac -version
echo Maven:
mvn -v
mvn -B clean package
if errorlevel 1 exit /b 1
echo Build finished. Check target\SoulHunter-3.2.1.jar
