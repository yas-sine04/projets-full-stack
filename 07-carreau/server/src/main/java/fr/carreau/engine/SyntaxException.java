package fr.carreau.engine;

class SyntaxException extends Exception {
  private final Value.Err error;

  SyntaxException(Value.Err error) {
    super(error.code(), null, false, false);
    this.error = error;
  }

  Value.Err error() {
    return error;
  }
}
