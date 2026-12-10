library(
        identifier: 'jenkins-lib-common@v5.6.6',
        retriever: modernSCM([
                $class: 'GitSCMSource',
                credentialsId: 'jenkins-integration-with-github-account',
                remote: 'git@github.com:zextras/jenkins-lib-common.git',
        ])
)

properties(defaultPipelineProperties())

boolean isBuildingTag() {
    return env.TAG_NAME ? true : false
}

pipeline {
    agent {
        node {
            label 'zextras-v1'
        }
    }

    environment {
        MVN_OPTS = "-Ddebug=0 -Dis-production=1 -Pprod"
        GITHUB_BOT_PR_CREDS = credentials('jenkins-integration-with-github-account')
        JAVA_OPTS = '-Dfile.encoding=UTF8'
        LC_ALL = 'C.UTF-8'
        MAVEN_OPTS = '-Xmx2g'
    }

    options {
        buildDiscarder(logRotator(numToKeepStr: '25'))
        skipDefaultCheckout()
        timeout(time: 2, unit: 'HOURS')
    }

    triggers {
        cron(env.BRANCH_IS_PRIMARY == 'true' ? 'H 5 * * *' : '')
    }

    stages {

        stage('Setup') {
            steps {
                checkout scm
                script {
                    gitMetadata()
                }
            }
        }

        stage('Build and test') {
            environment {
                K8S_IMAGE_PULL_SECRET = 'private-registry-secret'
            }
            steps {
                container('jdk-21') {
                    sh """
                        mvn ${MVN_OPTS} clean install
                        mkdir staging
                        cp -a store* right-manager \
                                client common packages soap \
                                staging/
                    """
                    stash includes: 'staging/**', name: 'staging'
                }
            }
            post {
                always {
                    junit allowEmptyResults: true,
                            testResults: '**/target/surefire-reports/*.xml,**/target/failsafe-reports/*.xml'
                }
            }
        }

        stage('Build and Package API Docs') {
            steps {
                container('jdk-21') {
                    sh """
                (
                    cd soap || { echo "Directory soap does not exist"; exit 1; }
                    mvn ${MVN_OPTS} antrun:run@generate-soap-docs
                )
                VERSION=\$(mvn help:evaluate -Dexpression=project.version -q -DforceStdout)
                mkdir -p docs
                tar -czf docs/carbonio-mailbox-api-docs-\${VERSION}.tar.gz -C soap/target/docs/soap .
            """
                }
                archiveArtifacts artifacts: 'docs/carbonio-mailbox-api-docs-*.tar.gz', allowEmptyArchive: true
            }
        }

        stage('Sonarqube Analysis') {
            steps {
                container('jdk-21') {
                    withSonarQubeEnv(credentialsId: 'sonarqube-user-token', installationName: 'SonarQube instance') {
                        sh """
                            mvn ${MVN_OPTS} \
                                jacoco:report \
                                sonar:sonar \
                                -Dsonar.coverage.jacoco.xmlReportPaths=**/target/site/jacoco/jacoco.xml \
                                -Dsonar.junit.reportPaths=target/surefire-reports,target/failsafe-reports \
                                -Dsonar.exclusions=**/com/zimbra/soap/mail/type/*.java,**/com/zimbra/soap/mail/message/*.java,**/com/zimbra/cs/account/ZAttr*.java,**/com/zimbra/common/account/ZAttr*.java
                        """
                    }
                }
            }
        }

        stage('Build and upload artifacts')
        {
            parallel {
                stage('Packages') {
                    stages {
                        stage('Build deb/rpm') {
                            steps {
                                echo 'Building deb/rpm packages'
                                buildStage([
                                        addCarbonioRepos: true,
                                        carbonioRepoCredentialId: 'artifactory-jenkins-gradle-properties-splitted',
                                        skipStash: true,
                                        buildDirs: ['staging/packages'],
                                ])
                            }
                        }
                        stage ('Publish packages') {
                            tools {
                                jfrog 'jfrog-cli'
                            }
                            steps {
                                uploadStage(
                                        yapPath: 'staging/packages/yap.json'
                                )
                            }
                        }
                    }
                }

                stage('Publish to maven') {
                    when {
                        anyOf {
                            buildingTag()
                            expression { params.PLAYGROUND }
                        }
                    }
                    steps {
                        script {
                            boolean pg = params.PLAYGROUND
                            mavenDeploy(
                                    container: 'jdk-21',
                                    mvnOpts: MVN_OPTS,
                                    extraArgs: '-DskipTests=true' + (pg ? ' -DaltDeploymentRepository=nexus-prod::https://repo.zextras.tools/repository/pg-public-maven-repo/' : ''),
                            )
                        }
                    }
                }

                stage('Build and Publish Docker images') {
                    steps {
                        dockerStage([
                                dockerfile: 'docker/mailbox/Dockerfile',
                                imageName : 'carbonio-mailbox',
                                platforms : ['linux/amd64', 'linux/arm64'] as Set,
                                ocLabels  : [
                                        title          : 'Carbonio Mailbox',
                                        descriptionFile: 'docker/mailbox/description.md'
                                ]
                        ])
                        dockerStage([
                                dockerfile: 'docker/mailbox-sidecar/Dockerfile',
                                imageName : 'carbonio-mailbox-sidecar',
                                platforms : ['linux/amd64', 'linux/arm64'] as Set,
                                ocLabels  : [
                                        title : 'Carbonio Mailbox Sidecar',
                                ]
                        ])
                        dockerStage([
                                dockerfile: 'docker/mailbox-admin-sidecar/Dockerfile',
                                imageName : 'carbonio-mailbox-admin-sidecar',
                                platforms : ['linux/amd64', 'linux/arm64'] as Set,
                                ocLabels  : [
                                        title : 'Carbonio Mailbox Admin Sidecar',
                                ]
                        ])
                        dockerStage([
                                dockerfile: 'docker/mailbox-nslookup-sidecar/Dockerfile',
                                imageName : 'carbonio-mailbox-nslookup-sidecar',
                                platforms : ['linux/amd64', 'linux/arm64'] as Set,
                                ocLabels  : [
                                        title : 'Carbonio Mailbox NSLookup Sidecar',
                                ]
                        ])
                        dockerStage([
                                dockerfile: 'docker/mailbox-internal-api-sidecar/Dockerfile',
                                imageName : 'carbonio-mailbox-internal-api-sidecar',
                                platforms : ['linux/amd64', 'linux/arm64'] as Set,
                                ocLabels  : [
                                        title : 'Carbonio Mailbox Internal API Sidecar',
                                ]
                        ])
                        dockerStage([
                                dockerfile: 'docker/authz-sidecar/Dockerfile',
                                imageName : 'carbonio-authz-sidecar',
                                platforms : ['linux/amd64', 'linux/arm64'] as Set,
                                ocLabels  : [
                                        title : 'Carbonio Authz Sidecar',
                                ]
                        ])
                        dockerStage([
                                dockerfile: 'docker/mariadb/Dockerfile',
                                imageName : 'carbonio-mariadb',
                                platforms : ['linux/amd64', 'linux/arm64'] as Set,
                                ocLabels  : [
                                        title          : 'Carbonio MariaDB',
                                        descriptionFile: 'docker/mariadb/description.md'
                                ]
                        ])
                    }
                }

                stage('k3d smoke tests') {
                    agent {
                        kubernetes {
                            inheritFrom 'docker-build-v1'
                            yamlMergeStrategy merge()
                            yaml '''
spec:
  containers:
  - name: dind
    resources:
      requests:
        cpu: "4"
        memory: "8Gi"
      limits:
        memory: "16Gi"
'''
                        }
                    }
                    options {
                        timeout(time: 75, unit: 'MINUTES')
                    }
                    steps {
                        checkout scm
                        unstash 'staging'
                        dir('k3d') {
                            checkout([
                                    $class: 'GitSCM',
                                    branches: [[name: '74afcb2d7aee58bbd1be21b239aecdf4f02fb976']],
                                    userRemoteConfigs: [[
                                            url: 'git@github.com:zextras/carbonio-k3d.git',
                                            credentialsId: 'jenkins-integration-with-github-account'
                                    ]]
                            ])
                        }
                        container('dind') {
                            sh 'apk add --no-cache bash make python3 curl'
                            sh 'timeout 60 sh -c "until docker info >/dev/null 2>&1; do sleep 1; done"'
                            sh 'cp -a staging/. .'
                            catchError(buildResult: 'UNSTABLE', stageResult: 'FAILURE') {
                                withCredentials([usernamePassword(credentialsId: 'private-registry', usernameVariable: 'REGISTRY_USER', passwordVariable: 'REGISTRY_PASS')]) {
                                    sh 'echo "$REGISTRY_PASS" | docker login registry.dev.zextras.com -u "$REGISTRY_USER" --password-stdin'
                                    sh 'docker build -f docker/mailbox/Dockerfile -t localhost/carbonio-mailbox:ci .'
                                    dir('k3d') {
                                        sh 'make prepare'
                                        sh 'make up CLUSTER_CIDR=10.142.0.0/16 SERVICE_CIDR=10.143.0.0/16 || { make status || true; exit 1; }'
                                        sh 'make import_image IMAGE=localhost/carbonio-mailbox:ci'
                                        writeFile file: 'chart/values.local.yaml', text: '''image:
  pullPolicy: IfNotPresent
images:
  carbonio-mailbox: localhost/carbonio-mailbox:ci
'''
                                        sh 'make upgrade || { make status || true; exit 1; }'
                                    }
                                }
                                sh '''
                                    docker run --rm --network host -v "$PWD/e2e:/e2e" -w /e2e \
                                        ghcr.io/orange-opensource/hurl:8.0.1 -k --test \
                                        --variable host=localhost --variable domain=carbonio.localhost \
                                        --glob '**/*.hurl'
                                '''
                            }
                        }
                    }
                    post {
                        cleanup {
                            container('dind') {
                                dir('k3d') {
                                    sh 'make down || true'
                                }
                            }
                        }
                    }
                }
            }

        }


        stage('Bump version and tag') {
            steps {
                script {
                    semanticRelease()
                }
            }
        }
    }
}
