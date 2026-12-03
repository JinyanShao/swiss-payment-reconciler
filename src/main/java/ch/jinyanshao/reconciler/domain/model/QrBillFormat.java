package ch.jinyanshao.reconciler.domain.model;

public enum QrBillFormat {
    PDF("application/pdf", "pdf"),
    SVG("image/svg+xml", "svg");

    private final String mediaType;
    private final String extension;

    QrBillFormat(String mediaType, String extension) {
        this.mediaType = mediaType;
        this.extension = extension;
    }

    public String mediaType() {
        return mediaType;
    }

    public String extension() {
        return extension;
    }
}
