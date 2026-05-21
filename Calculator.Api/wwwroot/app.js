let currentInput = '';
let previousInput = '';
let currentOperator = '';
let awaitingNextOperand = false;

const display = document.getElementById('display');
const errorMessage = document.getElementById('error-message');

function updateDisplay() {
    display.value = currentInput || previousInput || '0';
}

function clearDisplay() {
    currentInput = '';
    previousInput = '';
    currentOperator = '';
    awaitingNextOperand = false;
    errorMessage.textContent = '';
    updateDisplay();
}

function appendNumber(number) {
    errorMessage.textContent = '';
    if (awaitingNextOperand) {
        currentInput = number;
        awaitingNextOperand = false;
    } else {
        if (number === '.' && currentInput.includes('.')) return;
        currentInput = currentInput === '0' && number !== '.' ? number : currentInput + number;
    }
    updateDisplay();
}

function appendOperator(operator) {
    errorMessage.textContent = '';
    
    if (operator === 'percentage') {
        let operandStr = currentInput || previousInput;
        if (!operandStr) {
            errorMessage.textContent = 'Invalid input';
            return;
        }
        let operand = parseFloat(operandStr);
        if (isNaN(operand)) {
            errorMessage.textContent = 'Invalid input';
            return;
        }
        executeUnary(operator, operand);
        return;
    }

    if (currentOperator && !awaitingNextOperand) {
        calculate().then(() => {
            currentOperator = operator;
            awaitingNextOperand = true;
        });
    } else {
        previousInput = currentInput || previousInput || '0';
        currentOperator = operator;
        awaitingNextOperand = true;
        currentInput = '';
    }
}

async function executeUnary(operator, operand) {
    try {
        const response = await fetch('/api/calculator/calculate', {
            method: 'POST',
            headers: {
                'Content-Type': 'application/json'
            },
            body: JSON.stringify({
                Operand1: operand,
                Operator: operator
            })
        });

        const data = await response.json();

        if (!response.ok) {
            errorMessage.textContent = data.error || 'An error occurred';
            currentInput = '';
        } else {
            currentInput = data.result.toString();
            awaitingNextOperand = false;
        }
    } catch (error) {
        console.error('Calculation failed:', error);
        errorMessage.textContent = 'Network error';
    }

    updateDisplay();
}

async function calculate() {
    if (!currentOperator || awaitingNextOperand) return;

    const operand1 = parseFloat(previousInput);
    const operand2 = parseFloat(currentInput);

    if (isNaN(operand1) || isNaN(operand2)) return;

    try {
        const response = await fetch('/api/calculator/calculate', {
            method: 'POST',
            headers: {
                'Content-Type': 'application/json'
            },
            body: JSON.stringify({
                Operand1: operand1,
                Operand2: operand2,
                Operator: currentOperator
            })
        });

        const data = await response.json();

        if (!response.ok) {
            errorMessage.textContent = data.error || 'An error occurred';
            currentInput = '';
        } else {
            currentInput = data.result.toString();
            previousInput = '';
            currentOperator = '';
            awaitingNextOperand = true;
        }
    } catch (error) {
        console.error('Calculation failed:', error);
        errorMessage.textContent = 'Network error';
    }

    updateDisplay();
}
