package crumb;

public sealed interface Message permits UserText, AssistantTurn, ToolResults {}
