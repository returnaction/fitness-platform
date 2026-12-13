"""Compile only the T004 examples, using the existing Gradle distribution."""

from os import environ, pathsep
from pathlib import Path
from subprocess import run
from tempfile import TemporaryDirectory

HERE = Path(__file__).resolve().parent
GRADLE_HOME = Path(environ.get("GRADLE_USER_HOME", Path.home() / ".gradle"))
LIB = next((GRADLE_HOME / "wrapper/dists/gradle-9.3.1-all").glob("*/gradle-9.3.1/lib"), None)
if not LIB:
    raise SystemExit("Gradle 9.3.1-all wrapper cache required. See README.md")

with TemporaryDirectory() as output:
    classpath = pathsep.join([str(LIB / "gson-2.13.1.jar"), str(LIB / "kotlin-stdlib-2.2.21.jar"), output])
    run(["java", "-cp", str(LIB / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
         "-no-stdlib", "-no-reflect", "-classpath", classpath, "-d", output, "KotlinVectors.kt"],
        cwd=HERE, check=True)
    run(["javac", "-encoding", "UTF-8", "-cp", classpath, "-d", output,
         "JavaVectors.java", "SignatureVectorsTest.java"], cwd=HERE, check=True)
    run(["java", "-cp", classpath, "SignatureVectorsTest"], cwd=HERE, check=True)
