"""Exercise APK verification without SDK downloads or real signing material."""
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[2]
BASH = str(Path(os.environ.get('ProgramFiles', 'C:/Program Files'))/'Git/bin/bash.exe') if os.name == 'nt' else shutil.which('bash')


class AgentBuildTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.repo = Path(self.temp.name)
        (self.repo/'scripts').mkdir()
        for name in ['agent-env.sh', 'build-agent.sh']:
            shutil.copyfile(ROOT/'scripts'/name, self.repo/'scripts'/name)
        (self.repo/'native/libcore').mkdir(parents=True)
        (self.repo/'signing').mkdir()
        (self.repo/'signing/limcore.keystore').write_text('test fixture, not a private key')
        tools = self.repo/'sdk/build-tools/36.0.0'
        tools.mkdir(parents=True)
        scripts = {
            'keytool': '#!/bin/bash\nwhile [[ $# -gt 0 ]]; do if [[ $1 == -file ]]; then shift; printf public-test-certificate > "$1"; exit 0; fi; shift; done\nexit 1\n',
            'apksigner': '#!/bin/bash\nprintf "Signer #1 certificate SHA-256 digest: %s\\n" "$FAKE_DIGEST"\n',
            'go': '#!/bin/bash\nexit 0\n',
        }
        for name, content in scripts.items():
            path=tools/name
            path.write_text(content, newline='\n')
            path.chmod(0o755)
        gradle=self.repo/'gradlew'
        gradle.write_text('#!/bin/bash\nmkdir -p app/build/outputs/apk/release\ncp "$FIXTURE_APK" app/build/outputs/apk/release/app-release.apk\n', newline='\n')
        gradle.chmod(0o755)
        self.fixture=self.repo/'candidate.apk'
        sdk=(self.repo/'sdk').as_posix()
        if os.name == 'nt':
            sdk='/' + sdk[0].lower() + sdk[2:]
        self.env=dict(os.environ, ANDROID_HOME=sdk,
                      FIXTURE_APK=self.fixture.as_posix(),
                      LIMCORE_KEYSTORE=(self.repo/'signing/limcore.keystore').as_posix(),
                      FAKE_DIGEST=hashlib.sha256(b'public-test-certificate').hexdigest())

    def candidate(self, omit=None):
        with zipfile.ZipFile(self.fixture,'w') as apk:
            for abi in ['arm64-v8a','armeabi-v7a','x86_64']:
                for lib in ['libbyedpi.so','libhev-socks5-tunnel.so','libgojni.so']:
                    name=f'lib/{abi}/{lib}'
                    if name != omit:
                        apk.writestr(name,b'test-native-library')

    def build(self):
        return subprocess.run([BASH,(self.repo/'scripts/build-agent.sh').as_posix(),'android'],
                              env=self.env,capture_output=True,text=True)

    def test_valid_universal_and_original_certificate_are_accepted(self):
        self.candidate()
        result=self.build()
        self.assertEqual(result.returncode,0,result.stderr)

    def test_changed_signing_certificate_is_rejected(self):
        self.candidate()
        self.env['FAKE_DIGEST']='0'*64
        result=self.build()
        self.assertNotEqual(result.returncode,0)
        self.assertIn('Signing certificate mismatch',result.stderr)

    def test_missing_native_architecture_is_rejected(self):
        self.candidate(omit='lib/x86_64/libgojni.so')
        self.assertNotEqual(self.build().returncode,0)

    def test_retained_activation_preserves_java_proxy_and_caches(self):
        activation=self.repo/'activate.sh'
        activation.write_text('''export LIMCORE_ENV_ROOT=/retained
export JAVA_HOME=/retained/jdk
export ANDROID_HOME=/retained/sdk
export ANDROID_NDK_HOME=/retained/sdk/ndk/28.2.13676358
export GRADLE_USER_HOME=/retained/gradle
export JAVA_TOOL_OPTIONS="-Djavax.net.ssl.trustStore=/retained/java-cacerts -Dhttps.proxyHost=example.invalid"
export GOFLAGS="-mod=readonly -p=3 -buildvcs=false"
''',newline='\n')
        env=dict(self.env,LIMCORE_ENV_ACTIVATE=activation.as_posix())
        result=subprocess.run([BASH,'-c','source "$1"; printf "%s\\n" "$JAVA_HOME" "$ANDROID_HOME" "$GRADLE_USER_HOME" "$JAVA_TOOL_OPTIONS" "$GOFLAGS" "$LIMCORE_STATE"',
                               'verify',(self.repo/'scripts/agent-env.sh').as_posix()],
                              env=env,capture_output=True,text=True)
        self.assertEqual(result.returncode,0,result.stderr)
        self.assertEqual(result.stdout.splitlines(),[
            '/retained/jdk','/retained/sdk','/retained/gradle',
            '-Djavax.net.ssl.trustStore=/retained/java-cacerts -Dhttps.proxyHost=example.invalid',
            '-mod=readonly -p=3 -buildvcs=false','/retained/task-state'])


if __name__ == '__main__':
    unittest.main()
