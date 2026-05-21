var builder = WebApplication.CreateBuilder(args);
var app = builder.Build();

app.UseDefaultFiles();
app.UseStaticFiles();

app.MapPost("/api/calculator/calculate", (CalculationRequest req) =>
{
    if (req.Operator == "divide" && req.Operand2 == 0)
    {
        return Results.BadRequest(new { error = "Cannot divide by zero" });
    }

    double result = req.Operator switch
    {
        "add" => req.Operand1 + (req.Operand2 ?? 0.0),
        "subtract" => req.Operand1 - (req.Operand2 ?? 0.0),
        "multiply" => req.Operand1 * (req.Operand2 ?? 1.0),
        "divide" => req.Operand1 / (req.Operand2 ?? 1.0),
        "percentage" => req.Operand1 / 100.0,
        _ => double.NaN
    };

    if (double.IsNaN(result))
    {
        return Results.BadRequest(new { error = "Invalid operator" });
    }

    return Results.Ok(new CalculationResponse { Result = result });
});

app.Run();

public class CalculationRequest
{
    public double Operand1 { get; set; }
    public double? Operand2 { get; set; }
    public string Operator { get; set; } = string.Empty;
}

public class CalculationResponse
{
    public double Result { get; set; }
}

public partial class Program { }
