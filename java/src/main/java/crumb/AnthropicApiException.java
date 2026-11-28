package crumb;

public class AnthropicApiException extends RuntimeException {
    private final int statusCode;

    public AnthropicApiException(int statusCode, String message) {
        super(message);
        this.statusCode = statusCode;
    }

    public int statusCode() {
        return statusCode;
    }
}
