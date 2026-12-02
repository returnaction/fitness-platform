package io.github.returnaction.fitness.challenge.join.exception;

/** Причина отказа, которую получает игрок при вступлении. */
public class JoinRejectedException extends RuntimeException {
    public JoinRejectedException(String code) {
        super(code);
    }

    /** Возвращает сообщение игроку по сохранённой причине отказа. */
    public static String description(String code) {
        return switch (code) {
            case "challenge_not_found" -> "Челлендж не найден.";
            case "join_in_progress" -> "Предыдущая попытка ещё обрабатывается.";
            case "stake_already_reserved" -> "Ставка уже зарезервирована другой операцией.";
            case "already_joined" -> "Вы уже участвуете в челлендже.";
            case "recruitment_closed" -> "Набор закрыт.";
            case "scheduled_start_passed" -> "Время старта уже наступило.";
            case "challenge_full" -> "Свободных мест нет.";
            case "insufficient_coins" -> "Недостаточно монет для ставки.";
            default -> throw new IllegalStateException("Unknown join failure");
        };
    }
}
