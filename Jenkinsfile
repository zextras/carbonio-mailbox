library(
        identifier: 'jenkins-lib-common@custom_20102026',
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

// Tests and Sonar are skipped on request and on custom_* branches
boolean skipTests() {
    return params.SKIP_TESTS == true || customBranch()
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

    parameters {
        booleanParam defaultValue: false, description: 'Skip testing phase', name: 'SKIP_TESTS'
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

        stage('Build') {
            parallel {
                stage('Maven build') {
                    steps {
                        container('jdk-21') {
                            sh """
                        mvn ${MVN_OPTS} \
                            -DskipTests=true \
                            clean install
                        mkdir staging
                        cp -a store* right-manager \
                                client common packages soap jython-libs \
                                staging/
                    """
                            stash includes: 'staging/**', name: 'staging'
                        }
                    }
                }
            }
        }

        stage('UT, IT') {
            when {
                not { expression { skipTests() } }
            }
            environment {
                K8S_IMAGE_PULL_SECRET = 'private-registry-secret'
            }
            steps {
                container('jdk-21') {
                    sh "mvn ${MVN_OPTS} verify -DexcludedGroups=api,flaky,e2e"
                }
                junit allowEmptyResults: true,
                        testResults: '**/target/surefire-reports/*.xml,**/target/failsafe-reports/*.xml'
            }
        }
        stage('Flaky, API, E2E tests') {
                    when {
                        not { expression { skipTests() } }
                    }
                    steps {
                        container('jdk-21') {
                            sh """
                                mvn ${MVN_OPTS} verify -Dgroups=flaky,api
                                mvn ${MVN_OPTS} verify -Dgroups=e2e
                            """
                        }
                        junit allowEmptyResults: true,
                                testResults: '**/target/surefire-reports/*.xml,**/target/failsafe-reports/*.xml'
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
            when {
                not { expression { skipTests() } }
            }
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
                                    credentialsId: pg ? 'nexus-maven-settings.xml' : 'jenkins-maven-settings.xml',
                                    mvnOpts: MVN_OPTS,
                                    extraArgs: '-DskipTests=true' + (pg ? ' -DaltDeploymentRepository=nexus-prod::https://repo.zextras.tools/repository/pg-public-maven-repo/' : ''),
                                    mirrorToNexus: !pg,
                            )
                        }
                    }
                }

                stage('Build and Publish Docker images') {
                    when {
                        not { expression { customBranch() } }
                    }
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
            }

        }


        stage('Bump version and tag') {
            when { expression { !customBranch() } }
            steps {
                script {
                    semanticRelease()
                }
            }
        }
    }
}
