let currentInput = '';
let previousInput = '';
let currentOperator = '';
let awaitingNextOperand = false;

const display = document.getElementById('display');
const errorMessage = document.getElementById('error-message');
const calculatorGrid = document.getElementById('calculator-grid');
const calculatorContainer = document.getElementById('calculator-container');

const calculatorConfig = {
    columns: 5,
    buttons: [
        { label: '7', type: 'number', action: 'appendNumber', value: '7', colorClass: 'bg-gray-100 hover:bg-gray-200 font-bold' },
        { label: '8', type: 'number', action: 'appendNumber', value: '8', colorClass: 'bg-gray-100 hover:bg-gray-200 font-bold' },
        { label: '9', type: 'number', action: 'appendNumber', value: '9', colorClass: 'bg-gray-100 hover:bg-gray-200 font-bold' },
        { label: '/', type: 'operator', action: 'appendOperator', value: 'divide', colorClass: 'bg-gray-200 hover:bg-gray-300' },
        { label: 'C', type: 'clear', action: 'clearDisplay', colorClass: 'bg-red-500 text-white hover:bg-red-600' },

        { label: '4', type: 'number', action: 'appendNumber', value: '4', colorClass: 'bg-gray-100 hover:bg-gray-200 font-bold' },
        { label: '5', type: 'number', action: 'appendNumber', value: '5', colorClass: 'bg-gray-100 hover:bg-gray-200 font-bold' },
        { label: '6', type: 'number', action: 'appendNumber', value: '6', colorClass: 'bg-gray-100 hover:bg-gray-200 font-bold' },
        { label: '*', type: 'operator', action: 'appendOperator', value: 'multiply', colorClass: 'bg-gray-200 hover:bg-gray-300' },
        { label: '%', type: 'operator', action: 'appendOperator', value: 'modulus', colorClass: 'bg-gray-200 hover:bg-gray-300' },

        { label: '1', type: 'number', action: 'appendNumber', value: '1', colorClass: 'bg-gray-100 hover:bg-gray-200 font-bold' },
        { label: '2', type: 'number', action: 'appendNumber', value: '2', colorClass: 'bg-gray-100 hover:bg-gray-200 font-bold' },
        { label: '3', type: 'number', action: 'appendNumber', value: '3', colorClass: 'bg-gray-100 hover:bg-gray-200 font-bold' },
        { label: '-', type: 'operator', action: 'appendOperator', value: 'subtract', colorClass: 'bg-gray-200 hover:bg-gray-300' },
        { label: '=', type: 'calculate', action: 'calculate', colorClass: 'bg-blue-500 text-white hover:bg-blue-600 font-bold' },

        { label: '0', type: 'number', action: 'appendNumber', value: '0', colorClass: 'bg-gray-100 hover:bg-gray-200 font-bold' },
        { label: '.', type: 'number', action: 'appendNumber', value: '.', colorClass: 'bg-gray-100 hover:bg-gray-200 font-bold' },
        { label: '+', type: 'operator', action: 'appendOperator', value: 'add', colorClass: 'bg-gray-200 hover:bg-gray-300' },
        { label: '', type: 'empty', action: 'none', colorClass: 'invisible' },
        { label: '', type: 'empty', action: 'none', colorClass: 'invisible' }
    ]
};

function renderCalculator() {
    // Calculate width: Each button is ~64px (w-16) or if we keep p-3, it naturally sizes. 
    // Wait, let's use fixed dimensions to ensure uniform size as per requirements.
    // 1x1 grid unit. We'll set a fixed width and height for buttons in CSS.
    // E.g., 64px width per column + gaps (8px) + container padding (48px)
    // Width = columns * 64 + (columns - 1) * 8 + 48
    const colWidth = 64;
    const gap = 8;
    const padding = 48;
    const totalWidth = calculatorConfig.columns * colWidth + (calculatorConfig.columns - 1) * gap + padding;
    
    calculatorContainer.style.width = `${totalWidth}px`;
    calculatorGrid.style.gridTemplateColumns = `repeat(${calculatorConfig.columns}, 1fr)`;

    calculatorGrid.innerHTML = '';

    calculatorConfig.buttons.forEach(btn => {
        const buttonEl = document.createElement('button');
        
        // Base uniform styling. w-16 h-16 gives 64x64 px.
        buttonEl.className = `w-16 h-16 rounded transition ${btn.colorClass}`;
        buttonEl.textContent = btn.label;

        // Attach event listener dynamically
        buttonEl.addEventListener('click', () => {
            if (btn.action === 'appendNumber') {
                appendNumber(btn.value);
            } else if (btn.action === 'appendOperator') {
                appendOperator(btn.value);
            } else if (btn.action === 'clearDisplay') {
                clearDisplay();
            } else if (btn.action === 'calculate') {
                calculate();
            }
        });

        calculatorGrid.appendChild(buttonEl);
    });
}

// Initialize on load
renderCalculator();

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
