#!/bin/bash
# Most scripts start by installing system-level dependencies by running this script. Since each
# build step can potentially run on a freshly-created host, we need to make sure the necessary
# system packages are installed.

set -euo pipefail

JAVA_VERSION=27
YQ_VERSION=4.55.1
PYTHON_VERSION=3.14

install_corretto() {
    if [ -f "/usr/lib/jvm/java-${JAVA_VERSION}-amazon-corretto/bin/java" ]; then
        return
    fi

    echo "Installing Amazon Corretto ${JAVA_VERSION}..."
    sudo rpm --import https://yum.corretto.aws/corretto.key
    sudo curl -sL -o /etc/yum.repos.d/corretto.repo https://yum.corretto.aws/corretto.repo
    sudo dnf install -y "java-${JAVA_VERSION}-amazon-corretto-devel"
}

install_jq() {
    if command -v jq &>/dev/null; then
        return
    fi
    echo "Installing jq..."
    sudo dnf install -y jq
}

install_yq() {
    if command -v yq &>/dev/null && yq --version 2>&1 | grep -q "${YQ_VERSION}"; then
        return
    fi
    echo "Installing yq ${YQ_VERSION}..."
    sudo curl -sL -o /usr/local/bin/yq \
        "https://github.com/mikefarah/yq/releases/download/v${YQ_VERSION}/yq_linux_amd64"
    sudo chmod +x /usr/local/bin/yq
}

install_rsync() {
    if command -v rsync >& /dev/null; then
        return
    fi
    echo "Installing rsync..."
    sudo dnf install -y rsync
}

install_libatomic() {
    if ldconfig -p | grep 'libatomic\.so\.1[[:space:]]' >/dev/null; then
        return
    fi
    echo "Installing libatomic..."
    sudo dnf install -y libatomic
}

install_node() {
    local node_version
    node_version=$(<"$(dirname "${BASH_SOURCE[0]}")/../../.nvmrc")
    node_version=${node_version%%.*}
    if command -v node &>/dev/null && node --version 2>&1 | grep -q "^v${node_version}\."; then
        return
    fi
    echo "Installing Node.js ${node_version}..."
    curl -fsSL "https://rpm.nodesource.com/setup_${node_version}.x" | sudo bash -
    sudo dnf install -y libatomic nodejs
}

install_python() {
    if command -v python$PYTHON_VERSION > /dev/null; then
        return
    fi
    echo "Installing Python ${PYTHON_VERSION}..."
    sudo dnf install -y python$PYTHON_VERSION
}

echo "--- :linux: Install system packages"

for arg in "$@"; do
    case "$arg" in
        --java)   install_corretto ;;
        --jq)     install_jq ;;
        --yq)     install_yq ;;
        --rsync)  install_rsync ;;
        --libatomic) install_libatomic ;;
        --node)   install_node ;;
        --python) install_python ;;
        *)
            echo "Unknown argument: $arg"
            exit 1
            ;;
    esac
done
