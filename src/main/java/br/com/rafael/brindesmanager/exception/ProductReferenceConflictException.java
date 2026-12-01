package br.com.rafael.brindesmanager.exception;

public class ProductReferenceConflictException extends RuntimeException {
    public ProductReferenceConflictException(String reference) {
        super("Já existe um produto com a referência " + reference);
    }
}
