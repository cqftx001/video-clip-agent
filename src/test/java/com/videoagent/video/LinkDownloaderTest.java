package com.videoagent.video;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.videoagent.AppProperties;
import java.net.InetAddress;
import org.junit.jupiter.api.Test;

class LinkDownloaderTest {

    private final LinkDownloader strict = new LinkDownloader(new AppProperties("x", "ffmpeg", "ffprobe", null, null,
            new AppProperties.Link(false, 1000), null, null));

    @Test
    void onlyHttpsIsAllowed() {
        assertThatThrownBy(() -> strict.checkUrl("http://1.1.1.1/a.mp4")).hasMessageContaining("only https");
        assertThatThrownBy(() -> strict.checkUrl("file:///etc/passwd")).hasMessageContaining("only https");
        assertThatThrownBy(() -> strict.checkUrl("not a url")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void internalAddressesAreRejected() {
        for (String host : new String[] {"127.0.0.1", "localhost", "10.0.0.5", "192.168.1.1", "169.254.169.254", "[::1]"}) {
            assertThatThrownBy(() -> strict.checkUrl("https://" + host + "/a.mp4"))
                    .as(host).hasMessageContaining("internal address");
        }
    }

    @Test
    void publicAddressPasses() throws Exception {
        assertThat(strict.checkUrl("https://1.1.1.1/talk.mp4").getHost()).isEqualTo("1.1.1.1");
        assertThat(LinkDownloader.isInternal(InetAddress.getByName("fd12::1"))).isTrue();
        assertThat(LinkDownloader.isInternal(InetAddress.getByName("8.8.8.8"))).isFalse();
    }
}
