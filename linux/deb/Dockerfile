FROM debian@sha256:e67eeead736ff7bbe258ef088bff683635c561b1fcfefad0806c1df4ab49ce0e
RUN apt-get -o Acquire::Retries=2 -o Acquire::http::Timeout=25 -o Acquire::https::Timeout=25 update \
 && apt-get -o Acquire::Retries=2 -o Acquire::http::Timeout=25 -o Acquire::https::Timeout=25 install --no-install-recommends -y libgtk-4-1 libglib2.0-bin xvfb xauth xdotool dbus-x11 at-spi2-core fonts-noto-cjk desktop-file-utils appstream imagemagick passwd util-linux python3-pyatspi \
 && rm -rf /var/lib/apt/lists/*
RUN groupadd --gid 10001 weave-fixture && useradd --uid 10001 --gid 10001 --no-create-home --home-dir /tmp --shell /usr/sbin/nologin weave-fixture
