package br.com.rafael.brindesmanager.exception;

public class CategoryNameConflictException extends RuntimeException {
    public CategoryNameConflictException() {
        super("Já existe uma categoria com esse nome");
    }
}
